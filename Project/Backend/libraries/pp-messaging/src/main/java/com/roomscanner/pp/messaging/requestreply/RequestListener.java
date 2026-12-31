package com.roomscanner.pp.messaging.requestreply;

import java.time.Duration;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;

/**
 * Reads the request topics of the {@link RequestResponder}'s handlers and gives every record to it. The topics are
 * taken when the listener starts, so a service registers its handlers while its beans are created. With no handlers
 * nothing is subscribed.
 *
 * <p>One consumer group per service ({@code rs.pp.<service>}): the instances share the requests. Delivery is at
 * least once, so a handler may see a request twice and must be idempotent (contract §1.3).
 *
 * <p>If the broker refuses the listener (a missing ACL or a failed sign-in), it tries again every
 * {@link ReplyListener#AUTH_RETRY_INTERVAL} instead of stopping for good (#300).
 */
public final class RequestListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RequestListener.class);

    private final ConsumerFactory<String, String> consumerFactory;
    private final RequestResponder responder;
    private final String groupId;
    private final Duration authRetryInterval;
    private volatile KafkaMessageListenerContainer<String, String> container;

    public RequestListener(ConsumerFactory<String, String> consumerFactory, RequestResponder responder, String groupId) {
        this(consumerFactory, responder, groupId, ReplyListener.AUTH_RETRY_INTERVAL);
    }

    RequestListener(ConsumerFactory<String, String> consumerFactory, RequestResponder responder, String groupId,
                    Duration authRetryInterval) {
        this.consumerFactory = consumerFactory;
        this.responder = responder;
        this.groupId = groupId;
        this.authRetryInterval = authRetryInterval;
    }

    @Override
    public synchronized void start() {
        Set<String> topics = responder.requestTopics();
        if (topics.isEmpty() || container != null) {
            return;
        }
        ContainerProperties properties = new ContainerProperties(topics.toArray(String[]::new));
        properties.setGroupId(groupId);
        properties.setAuthExceptionRetryInterval(authRetryInterval);
        properties.setMessageListener((MessageListener<String, String>) record ->
                responder.onRecord(record.key(), record.value()).whenComplete((ignored, failure) -> {
                    if (failure != null) {
                        // The asker did not get this reply; its timeout makes it resend (D1).
                        log.warn("Reply to {} was not written: {}", record.topic(), failure.toString());
                    }
                }));
        container = new KafkaMessageListenerContainer<>(consumerFactory, properties);
        container.setBeanName("ppRequestListener");
        container.start();
        log.info("Request listener started on {} (group {})", topics, groupId);
    }

    @Override
    public synchronized void stop() {
        if (container != null) {
            container.stop();
            container = null;
        }
    }

    @Override
    public boolean isRunning() {
        return container != null && container.isRunning();
    }
}
