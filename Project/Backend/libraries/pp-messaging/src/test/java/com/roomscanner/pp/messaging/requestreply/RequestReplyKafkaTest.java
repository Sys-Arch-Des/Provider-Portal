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
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/** Request/reply against a real Kafka 4.1.1 (the version on Machine 4): success, and UNKNOWN after four sends. */
@Testcontainers
class RequestReplyKafkaTest {

    private static final KafkaOperation ASKED = KafkaOperations.PP_02_LIST_ROOMS;
    private static final KafkaOperation UNANSWERED = KafkaOperations.PP_03_GET_ROOM;

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    private static PpKafkaClients clients;
    private static ReplyCorrelator correlator;
    private static ReplyListener replyListener;
    private static RequestListener requestListener;
    private static final EnvelopeCodec CODEC = new EnvelopeCodec();

    @BeforeAll
    static void startClientsAndAnswerer() throws Exception {
        Properties admin = new Properties();
        admin.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (Admin client = Admin.create(admin)) {
            // PP-02 and PP-03 share their topics, so list each topic once
            client.createTopics(Stream.of(ASKED.requestTopic(), ASKED.replyTopic(), UNANSWERED.requestTopic(),
                            UNANSWERED.replyTopic()).distinct().map(topic -> new NewTopic(topic, 1, (short) 1)).toList())
                    .all().get();
        }
        KafkaProperties properties = new KafkaProperties();
        properties.setBootstrapServers(List.of(KAFKA.getBootstrapServers()));
        clients = new PpKafkaClients(properties, null, Duration.ofSeconds(5));

        correlator = new ReplyCorrelator(CODEC);
        replyListener = new ReplyListener(clients.consumerFactory(), List.of(ASKED.replyTopic()),
                "test.replies." + UUID.randomUUID(), correlator);
        replyListener.start();

        // Answers PP-02 only; a PP-03 request on its topic has no handler here, so it is never answered.
        RequestResponder responder = new RequestResponder(new KafkaEnvelopeSender(clients.template()), CODEC)
                .on(ASKED, payload -> Reply.ok(Map.of("echo", payload.get("providerId").asText())));
        requestListener = new RequestListener(clients.consumerFactory(), responder, "rs.pp.test-" + UUID.randomUUID());
        requestListener.start();
        replyListener.ready().get(30, java.util.concurrent.TimeUnit.SECONDS);
    }

    @AfterAll
    static void stop() {
        requestListener.stop();
        replyListener.stop();
        clients.destroy();
    }

    private static RequestReplyClient client(RetryPolicy policy) {
        return new RequestReplyClient(new KafkaEnvelopeSender(clients.template()), correlator, CODEC, policy,
                replyListener.ready(), Duration.ofSeconds(10));
    }

    @Test
    void aRequestIsAnsweredThroughKafkaAndMatchedByCorrelationId() throws Exception {
        try (RequestReplyClient client = client(RetryPolicy.DEFAULT)) {
            RequestOutcome<JsonNode> outcome = client.request(ASKED, "provider-1", Map.of("providerId", "p-1"))
                    .get(20, java.util.concurrent.TimeUnit.SECONDS);

            assertThat(outcome).isInstanceOfSatisfying(RequestOutcome.Success.class, success -> {
                assertThat(success.attemptsSent()).isEqualTo(1);
                assertThat(((JsonNode) success.data()).get("echo").asText()).isEqualTo("p-1");
            });
        }
    }

    @Test
    void aRequestNobodyAnswersEndsAsUnknownAfterFourSends() throws Exception {
        try (RequestReplyClient client = client(new RetryPolicy(3, Duration.ofMillis(500)))) {
            RequestOutcome<JsonNode> outcome = client.request(UNANSWERED, "room-1", Map.of("roomId", "r-1"))
                    .get(20, java.util.concurrent.TimeUnit.SECONDS);

            assertThat(outcome).isInstanceOf(RequestOutcome.Unknown.class);
            assertThat(outcome.attemptsSent()).isEqualTo(4);
        }
    }
}
