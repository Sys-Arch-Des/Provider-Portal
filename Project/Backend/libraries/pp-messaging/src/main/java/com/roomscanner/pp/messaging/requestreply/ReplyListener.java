package com.roomscanner.pp.messaging.requestreply;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;

/**
 * Reads the service's reply topics and hands every record to the {@link ReplyCorrelator}.
 *
 * <p>Each instance has its own consumer group and starts at the latest offset, so every instance sees every reply and
 * keeps only the ones it waits for. A reply nobody waits for is dropped, and the request then ends as UNKNOWN.
 *
 * <p>{@link #ready()} completes once partitions are assigned <em>and</em> the position on each is fixed. Only replies
 * published after that are guaranteed to be read, so {@link RequestReplyClient} holds back its first send until then.
 *
 * <p>If the broker refuses the listener (for example the reply topic's ACL is granted after the service started), it
 * tries again every {@link #AUTH_RETRY_INTERVAL} instead of stopping (#300). Once the ACL is granted, the reply
 * partition can still take up to 5 minutes to arrive: Kafka's client only learns about it when it refreshes its topic
 * list ({@code metadata.max.age.ms}, 5 minutes by default). Calls end as UNKNOWN until then, but no restart is needed.
 */
public final class ReplyListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ReplyListener.class);

    /**
     * #300: how long a listener waits before it tries again after the broker refused it (a missing ACL on a topic or
     * group, or a failed sign-in). Without it Spring stops the listener for good: no reply is read until a restart.
     */
    static final Duration AUTH_RETRY_INTERVAL = Duration.ofSeconds(10);

    private final KafkaMessageListenerContainer<String, String> container;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();

    public ReplyListener(ConsumerFactory<String, String> consumerFactory, List<String> replyTopics, String groupId,
                         ReplyCorrelator correlator) {
        this(consumerFactory, replyTopics, groupId, correlator, AUTH_RETRY_INTERVAL);
    }

    ReplyListener(ConsumerFactory<String, String> consumerFactory, List<String> replyTopics, String groupId,
                  ReplyCorrelator correlator, Duration authRetryInterval) {
        if (replyTopics.isEmpty()) {
            this.container = null;
            this.ready.complete(null); // no replies expected, nothing to wait for
            return;
        }
        ContainerProperties properties = new ContainerProperties(replyTopics.toArray(String[]::new));
        properties.setGroupId(groupId);
        properties.setAuthExceptionRetryInterval(authRetryInterval);
        Properties overrides = new Properties();
        overrides.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        properties.setKafkaConsumerProperties(overrides);
        properties.setMessageListener((MessageListener<String, String>) record -> correlator.onReply(record.value()));
        properties.setConsumerRebalanceListener(new ConsumerAwareRebalanceListener() {
            @Override
            public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
                warnIfShared(consumer, replyTopics, groupId);
                if (partitions.isEmpty()) {
                    return; // e.g. the reply topic does not exist yet
                }
                // position() resolves "latest" now; otherwise the offset is fixed on the first poll and a reply
                // published in between would be skipped.
                partitions.forEach(consumer::position);
                if (ready.complete(null)) {
                    log.info("Reply listener ready on {} ({} partitions, group {})", replyTopics, partitions.size(), groupId);
                }
            }
        });
        this.container = new KafkaMessageListenerContainer<>(consumerFactory, properties);
        this.container.setBeanName("ppReplyListener");
    }

    /**
     * #300: a copy that holds only some of the reply partitions loses the replies on the others, and its calls end as
     * UNKNOWN. There are two causes, and from inside the copy they look the same, so the message names both:
     * <ul>
     *   <li>another running copy uses the same group (for example two machines that both set INSTANCE=1), so Kafka
     *       gives each reply partition to one copy only; this lasts until the group is changed;</li>
     *   <li>the reply topic was only just granted after a refusal, and Kafka's client has not refreshed its topic list
     *       yet; this ends by itself within {@code metadata.max.age.ms} (5 minutes by default).</li>
     * </ul>
     * Nothing else shows either case, so it is logged loudly.
     */
    private static void warnIfShared(Consumer<?, ?> consumer, List<String> replyTopics, String groupId) {
        int total = 0;
        for (String topic : replyTopics) {
            try {
                List<PartitionInfo> partitions = consumer.partitionsFor(topic, Duration.ofSeconds(1));
                total += partitions == null ? 0 : partitions.size();
            } catch (KafkaException e) {
                return; // the topic is unknown or the broker is slow: nothing to compare with
            }
        }
        int held = consumer.assignment().size();
        if (total > 0 && held < total) {
            log.error("Reply group {} gives this copy {} of {} reply partitions, so replies to this copy's requests "
                    + "can be lost. Either another running copy uses the same group (leave INSTANCE unset so each copy "
                    + "gets its own group), or the reply topic was only just granted and Kafka has not refreshed its "
                    + "topic list yet (this ends by itself within metadata.max.age.ms, 5 minutes by default) (#300).",
                    groupId, held, total);
        }
    }

    /** Completes when replies published from now on will be read. Never completes exceptionally. */
    public CompletableFuture<Void> ready() {
        return ready;
    }

    @Override
    public void start() {
        if (container != null) {
            container.start();
        }
    }

    @Override
    public void stop() {
        if (container != null) {
            container.stop();
        }
    }

    @Override
    public boolean isRunning() {
        return container != null && container.isRunning();
    }
}
