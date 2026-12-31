package com.roomscanner.pp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.Reply;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.mock.MockConsumerFactory;

/**
 * #300: the broker refuses a listener when an ACL is missing, for example when a topic or its ACL is created after the
 * service started. Spring then stops a listener for good unless an auth-exception retry interval is set, and every
 * request ends as UNKNOWN (503) until a restart. These tests make the first poll fail with
 * {@link TopicAuthorizationException} and check that the listener tries again and then works, without a restart.
 *
 * <p>A {@link MockConsumer} hands out the partition on a chosen poll. With a real broker the partition only comes when
 * Kafka's client refreshes its topic list, up to {@code metadata.max.age.ms} (5 minutes by default) after the grant.
 */
@ExtendWith(OutputCaptureExtension.class)
class ListenerAuthRetryTest {

    private static final Duration RETRY = Duration.ofMillis(200);

    private ReplyListener replyListener;
    private RequestListener requestListener;

    @AfterEach
    void stop() {
        if (replyListener != null) {
            replyListener.stop();
        }
        if (requestListener != null) {
            requestListener.stop();
        }
    }

    /** A consumer whose first poll is refused and whose second poll is given the topic's only partition. */
    private static MockConsumer<String, String> refusedOnceThenAssigned(String topic, Runnable whenAssigned) {
        TopicPartition partition = new TopicPartition(topic, 0);
        MockConsumer<String, String> consumer = new MockConsumer<>(OffsetResetStrategy.LATEST);
        consumer.updateBeginningOffsets(Map.of(partition, 0L));
        consumer.updateEndOffsets(Map.of(partition, 0L));
        consumer.setPollException(new TopicAuthorizationException(Set.of(topic)));
        // Poll tasks run before the poll exception is thrown, so the first task must do nothing: the partition is
        // only assigned on the second poll, which a listener that stopped on the refusal never makes.
        consumer.schedulePollTask(() -> { });
        consumer.schedulePollTask(() -> {
            consumer.rebalance(List.of(partition));
            whenAssigned.run();
        });
        return consumer;
    }

    @Test
    void theReplyListenerTriesAgainAfterTheBrokerRefusedItAndThenBecomesReady() {
        String topic = "rs.cp.rating.response";
        MockConsumer<String, String> consumer = refusedOnceThenAssigned(topic, () -> { });
        replyListener = new ReplyListener(new MockConsumerFactory<>(() -> consumer), List.of(topic),
                "rs.pp.rating.replies.test", new ReplyCorrelator(new EnvelopeCodec()), RETRY);

        replyListener.start();

        assertThat(replyListener.ready()).succeedsWithin(Duration.ofSeconds(10));
        assertThat(replyListener.isRunning()).isTrue();
    }

    /**
     * One copy, a group of its own, a reply topic granted late: after the refusal the copy first joins with the old
     * topic list and gets no partition, then gets it once the list is refreshed. The ERROR logged in between must not
     * blame only a second copy, because there is none.
     */
    @Test
    void aReplyTopicGrantedLateIsReadOnceKafkaSeesItAndTheErrorNamesBothCauses(CapturedOutput output) {
        String topic = "rs.cp.rating.response";
        TopicPartition partition = new TopicPartition(topic, 0);
        MockConsumer<String, String> consumer = new MockConsumer<>(OffsetResetStrategy.LATEST);
        consumer.updateBeginningOffsets(Map.of(partition, 0L));
        consumer.updateEndOffsets(Map.of(partition, 0L));
        consumer.updatePartitions(topic, List.of(new PartitionInfo(topic, 0, null, new Node[0], new Node[0])));
        consumer.setPollException(new TopicAuthorizationException(Set.of(topic)));
        consumer.schedulePollTask(() -> { });                                // 1st poll: refused
        consumer.schedulePollTask(() -> consumer.rebalance(List.of()));      // 2nd poll: joined with the old list
        consumer.schedulePollTask(() -> consumer.rebalance(List.of(partition))); // 3rd poll: list refreshed
        replyListener = new ReplyListener(new MockConsumerFactory<>(() -> consumer), List.of(topic),
                "rs.pp.rating.replies.late", new ReplyCorrelator(new EnvelopeCodec()), RETRY);

        replyListener.start();

        assertThat(replyListener.ready()).succeedsWithin(Duration.ofSeconds(10));
        assertThat(output).contains("gives this copy 0 of 1 reply partitions")
                .contains("another running copy uses the same group")
                .contains("the reply topic was only just granted");
    }

    @Test
    void theRequestListenerTriesAgainAfterTheBrokerRefusedIt() throws InterruptedException {
        KafkaOperation operation = KafkaOperations.PP_02_LIST_ROOMS;
        RequestResponder responder = new RequestResponder((replyTopic, key, json) ->
                CompletableFuture.completedFuture(null), new EnvelopeCodec());
        responder.on(operation, payload -> Reply.ok(Map.of()));
        String topic = responder.requestTopics().iterator().next();
        CountDownLatch assigned = new CountDownLatch(1);
        MockConsumer<String, String> consumer = refusedOnceThenAssigned(topic, assigned::countDown);
        requestListener = new RequestListener(new MockConsumerFactory<>(() -> consumer), responder, "rs.pp.test", RETRY);

        requestListener.start();

        assertThat(assigned.await(10, TimeUnit.SECONDS)).as("partition assigned after the refusal").isTrue();
        assertThat(requestListener.isRunning()).isTrue();
    }
}
