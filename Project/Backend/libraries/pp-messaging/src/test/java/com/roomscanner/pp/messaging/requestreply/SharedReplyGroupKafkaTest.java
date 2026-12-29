package com.roomscanner.pp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.messaging.autoconfigure.PpKafkaClients;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ConsumerGroupDescription;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.ConsumerGroupState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * #300 on a real Kafka 4.1.1 (the Machine 4 version), with a one-partition reply topic as on Machine 4. Two copies of
 * one service that share a reply group (both Compose files used to set INSTANCE=1, so two machines got the same
 * group): Kafka gives the reply partition to one copy only, and every request of the other copy ends as UNKNOWN (503
 * for a provider), the same symptom as R1 in ratings-joint-test.md (whose most likely cause is a stopped listener, see
 * {@link ListenerAuthRetryTest}). With a reply group of its own each copy gets its replies.
 */
@Testcontainers
class SharedReplyGroupKafkaTest {

    private static final KafkaOperation ASKED = KafkaOperations.PP_02_LIST_ROOMS;
    private static final EnvelopeCodec CODEC = new EnvelopeCodec();

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    private static PpKafkaClients clients;
    private static RequestListener answerer;
    private static Properties admin;

    private final List<Copy> copies = new ArrayList<>();

    @BeforeAll
    static void topicsAndAnswerer() throws Exception {
        admin = new Properties();
        admin.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (Admin client = Admin.create(admin)) {
            client.createTopics(List.of(new NewTopic(ASKED.requestTopic(), 1, (short) 1),
                    new NewTopic(ASKED.replyTopic(), 1, (short) 1))).all().get();
        }
        KafkaProperties properties = new KafkaProperties();
        properties.setBootstrapServers(List.of(KAFKA.getBootstrapServers()));
        clients = new PpKafkaClients(properties, null, Duration.ofSeconds(5));
        RequestResponder responder = new RequestResponder(new KafkaEnvelopeSender(clients.template()), CODEC)
                .on(ASKED, payload -> Reply.ok(Map.of("echo", payload.get("providerId").asText())));
        String group = "rs.pp.test-answerer-" + UUID.randomUUID();
        answerer = new RequestListener(clients.consumerFactory(), responder, group);
        answerer.start();
        awaitStable(group, 1);
    }

    @AfterEach
    void stopCopies() {
        copies.forEach(Copy::stop);
    }

    @AfterAll
    static void stop() {
        answerer.stop();
        clients.destroy();
    }

    @Test
    void twoCopiesThatShareAReplyGroupLoseTheRepliesOfOneOfThem() throws Exception {
        String shared = "rs.pp.rating.replies." + UUID.randomUUID(); // as rs.pp.rating.replies.1 on both machines
        Copy first = start(shared);
        Copy second = start(shared);
        awaitStable(shared, 2);

        List<RequestOutcome<JsonNode>> outcomes = List.of(first.ask(), second.ask());

        // Kafka gave the single reply partition to one copy: the other one never sees its replies.
        assertThat(outcomes).filteredOn(outcome -> outcome instanceof RequestOutcome.Success).hasSize(1);
        assertThat(outcomes).filteredOn(outcome -> outcome instanceof RequestOutcome.Unknown).hasSize(1);
    }

    @Test
    void eachCopyWithItsOwnReplyGroupGetsItsReplies() throws Exception {
        String one = "rs.pp.rating.replies." + UUID.randomUUID();
        String two = "rs.pp.rating.replies." + UUID.randomUUID();
        Copy first = start(one);
        Copy second = start(two);
        awaitStable(one, 1);
        awaitStable(two, 1);

        assertThat(first.ask()).isInstanceOf(RequestOutcome.Success.class);
        assertThat(second.ask()).isInstanceOf(RequestOutcome.Success.class);
    }

    // ---- Helpers ----

    private Copy start(String replyGroup) {
        Copy copy = new Copy(replyGroup);
        copies.add(copy);
        return copy;
    }

    /** One copy of the service: its own reply listener and correlator, as in a separate JVM. */
    private static final class Copy {

        private final ReplyListener replies;
        private final RequestReplyClient client;

        Copy(String replyGroup) {
            ReplyCorrelator correlator = new ReplyCorrelator(CODEC);
            replies = new ReplyListener(clients.consumerFactory(), List.of(ASKED.replyTopic()), replyGroup, correlator);
            replies.start();
            // One resend of 1 s keeps the lost case short; a copy without partitions sends after 2 s anyway.
            client = new RequestReplyClient(new KafkaEnvelopeSender(clients.template()), correlator, CODEC,
                    new RetryPolicy(1, Duration.ofSeconds(1)), replies.ready(), Duration.ofSeconds(2));
        }

        RequestOutcome<JsonNode> ask() throws Exception {
            return client.request(ASKED, "provider-1", Map.of("providerId", "p-1")).get(30, TimeUnit.SECONDS);
        }

        void stop() {
            client.close();
            replies.stop();
        }
    }

    /** Waits until the group is stable with this many members and its partitions are given out. */
    private static void awaitStable(String group, int members) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        try (Admin client = Admin.create(admin)) {
            while (System.nanoTime() < deadline) {
                ConsumerGroupDescription description = client.describeConsumerGroups(List.of(group)).all().get()
                        .get(group);
                boolean assigned = description.members().stream()
                        .anyMatch(member -> !member.assignment().topicPartitions().isEmpty());
                if (description.state() == ConsumerGroupState.STABLE && description.members().size() == members
                        && assigned) {
                    return;
                }
                Thread.sleep(200);
            }
        }
        throw new IllegalStateException("group " + group + " was not stable with " + members + " members in 60 s");
    }
}
