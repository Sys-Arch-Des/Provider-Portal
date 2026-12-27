package com.roomscanner.pp.discount;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.discount.messaging.DiscountOperations;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.requestreply.RequestOutcome;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Part 2 of M2-15: Booking's quote lookup over a real Kafka 4.1.1 (the Machine 4 version) and PostgreSQL 17.
 * The test asks with pp-messaging's {@link RequestReplyClient}, as Booking will: a {@code Success} outcome means
 * the reply came back on {@code pp.discount.response} with the request's correlationId and the reply type.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "pp.messaging.reply-topics=" + DiscountOperations.QUOTE_RESPONSE_TOPIC
})
@Testcontainers
class DiscountQuoteResponderKafkaTest {

    private static final String ROOM_EVENTS = "pp.room.events";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.1");

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    /** The library never creates topics (the Machine 4 operator does), so the test creates them first. */
    @BeforeAll
    static void createTopics() throws Exception {
        try (Admin admin = Admin.create(adminProperties())) {
            admin.createTopics(List.of(
                    new NewTopic(DiscountOperations.QUOTE_REQUEST_TOPIC, 1, (short) 1),
                    new NewTopic(DiscountOperations.QUOTE_RESPONSE_TOPIC, 1, (short) 1),
                    new NewTopic(ROOM_EVENTS, 1, (short) 1))).all().get();
        }
    }

    @Autowired
    RequestReplyClient client;

    @Autowired
    JdbcTemplate jdbc;

    private static boolean listenerReady;

    private final UUID providerA = UUID.randomUUID();
    private final UUID providerB = UUID.randomUUID();
    private final UUID room = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        if (!listenerReady) {
            awaitAssignment("rs.pp.discount"); // the request listener starts at "latest"
            listenerReady = true;
        }
        jdbc.update("DELETE FROM room_policy");
        jdbc.update("DELETE FROM discount_package");
        jdbc.update("DELETE FROM room_owner");
        // The room is provider A's, as the Room Service's room events say (#106).
        jdbc.update("INSERT INTO room_owner (room_id, provider_id, source_version) VALUES (?, ?, 1)", room, providerA);
    }

    @Test
    void aRoomWithAnActivePackageGetsItsIdAndPercentage() throws Exception {
        UUID pkg = insertPackage(providerA, "15.00", "ACTIVE");
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)", room, pkg, providerA);

        RequestOutcome<JsonNode> outcome = ask(Map.of("roomId", room.toString(), "providerId", providerA.toString()));

        assertThat(outcome).isInstanceOfSatisfying(RequestOutcome.Success.class, success -> {
            assertThat(success.repliedAttempt()).isEqualTo(1);
            JsonNode data = (JsonNode) success.data();
            assertThat(data.get("roomId").asText()).isEqualTo(room.toString());
            assertThat(data.get("providerId").asText()).isEqualTo(providerA.toString());
            assertThat(data.get("discountPackageId").asText()).isEqualTo(pkg.toString());
            assertThat(data.get("discountPercent").decimalValue()).isEqualByComparingTo(new BigDecimal("15"));
        });

        // Read the raw reply off pp.discount.response: it carries the request's own correlationId and the reply type.
        JsonNode reply = rawReply(outcome.correlationId());
        assertThat(reply.get("correlationId").asText()).isEqualTo(outcome.correlationId());
        assertThat(reply.get("type").asText()).isEqualTo("discount.quote.response");
    }

    @Test
    void aRoomWithoutAPackageGetsNoDiscount() throws Exception {
        assertNoDiscount(ask(Map.of("roomId", room.toString(), "providerId", providerA.toString())));
    }

    @Test
    void aRoomOfAnotherProviderGetsNoDiscount() throws Exception {
        UUID pkg = insertPackage(providerA, "20.00", "ACTIVE");
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)", room, pkg, providerA);

        assertNoDiscount(ask(Map.of("roomId", room.toString(), "providerId", providerB.toString())));
    }

    @Test
    void aPackageThatIsNotActiveGivesNoDiscount() throws Exception {
        // Ending removes the room policies; this row simulates one left behind, to show the status check holds.
        UUID pkg = insertPackage(providerA, "10.00", "DRAFT");
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)", room, pkg, providerA);

        assertNoDiscount(ask(Map.of("roomId", room.toString(), "providerId", providerA.toString())));
    }

    @Test
    void anEndedPackageGivesNoDiscount() throws Exception {
        // Same as above for CANCELLED, the status ending a package sets.
        UUID pkg = insertPackage(providerA, "10.00", "CANCELLED");
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)", room, pkg, providerA);

        assertNoDiscount(ask(Map.of("roomId", room.toString(), "providerId", providerA.toString())));
    }

    @Test
    void aPolicyOnARoomThatIsNotTheProvidersGivesNoDiscount() throws Exception {
        // A policy left from before #106: provider B put its package on A's room.
        UUID pkg = insertPackage(providerB, "30.00", "ACTIVE");
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)", room, pkg, providerB);

        assertNoDiscount(ask(Map.of("roomId", room.toString(), "providerId", providerB.toString())));
    }

    @Test
    void roomEventsKeepTheOwnerAndRemoveAnotherProvidersPackage() throws Exception {
        UUID newRoom = UUID.randomUUID();
        UUID pkgOfA = insertPackage(providerA, "15.00", "ACTIVE");

        publishRoom(newRoom, providerA, 1);
        awaitOwner(newRoom, providerA);
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)",
                newRoom, pkgOfA, providerA);

        // An older event arriving late changes nothing.
        publishRoom(newRoom, providerB, 0);
        // The room moves to B: A's package must not stay on B's room.
        publishRoom(newRoom, providerB, 2);
        awaitOwner(newRoom, providerB);

        assertThat(jdbc.queryForObject("SELECT source_version FROM room_owner WHERE room_id = ?", Long.class, newRoom))
                .isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM room_policy WHERE room_id = ?", Integer.class, newRoom))
                .isZero();
        assertNoDiscount(ask(Map.of("roomId", newRoom.toString(), "providerId", providerA.toString())));
    }

    @Test
    void aRequestWithoutValidIdsGetsAValidationError() throws Exception {
        RequestOutcome<JsonNode> outcome = ask(Map.of("roomId", "not-a-uuid", "providerId", providerA.toString()));

        assertThat(outcome).isInstanceOfSatisfying(RequestOutcome.ErrorReply.class, reply -> {
            assertThat(reply.error().code()).isEqualTo("VALIDATION_ERROR");
            assertThat(reply.error().retryable()).isFalse();
        });
    }

    // ---- Helpers ----

    /** Publishes a room.upserted envelope as the Room Service's outbox relay does (M2-04, #98). */
    private static void publishRoom(UUID roomId, UUID providerId, long version) throws Exception {
        Properties properties = adminProperties();
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        String envelope = new EnvelopeCodec().encode(MessageEnvelope.event("room.upserted", Map.of(
                "roomId", roomId.toString(), "providerId", providerId.toString(), "branchId", UUID.randomUUID().toString(),
                "name", "Double", "status", "ACTIVE", "sourceVersion", version)));
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(properties)) {
            producer.send(new ProducerRecord<>(ROOM_EVENTS, roomId.toString(), envelope)).get(10, TimeUnit.SECONDS);
        }
    }

    private void awaitOwner(UUID roomId, UUID expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            List<UUID> owner = jdbc.queryForList("SELECT provider_id FROM room_owner WHERE room_id = ?", UUID.class, roomId);
            if (owner.equals(List.of(expected))) {
                return;
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("room " + roomId + " did not get owner " + expected + " within 30 s");
    }

    private RequestOutcome<JsonNode> ask(Map<String, String> payload) throws Exception {
        return client.request(DiscountOperations.QUOTE, payload.get("roomId"), payload).get(30, TimeUnit.SECONDS);
    }

    private static void assertNoDiscount(RequestOutcome<JsonNode> outcome) {
        assertThat(outcome).isInstanceOfSatisfying(RequestOutcome.Success.class, success -> {
            JsonNode data = (JsonNode) success.data();
            assertThat(data.get("discountPackageId").isNull()).isTrue();
            assertThat(data.get("discountPercent").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
        });
    }

    private UUID insertPackage(UUID provider, String percent, String status) {
        UUID id = UUID.randomUUID();
        // A CANCELLED row needs cancelled_at (ck_discount_package_cancelled); every other status must leave it null.
        jdbc.update("INSERT INTO discount_package (package_id, provider_id, name, discount_percent, status, cancelled_at)"
                + " VALUES (?, ?, 'Test', ?, ?, CASE WHEN ? = 'CANCELLED' THEN now() END)",
                id, provider, new BigDecimal(percent), status, status);
        return id;
    }

    /** Reads pp.discount.response from the start with its own group and returns the envelope with that correlationId. */
    private static JsonNode rawReply(String correlationId) throws Exception {
        Properties properties = adminProperties();
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "test-raw-reply-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        ObjectMapper mapper = new ObjectMapper();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties)) {
            consumer.subscribe(List.of(DiscountOperations.QUOTE_RESPONSE_TOPIC));
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    JsonNode envelope = mapper.readTree(record.value());
                    if (correlationId.equals(envelope.path("correlationId").asText())) {
                        return envelope;
                    }
                }
            }
        }
        throw new IllegalStateException("no reply with correlationId " + correlationId + " on the response topic");
    }

    private static Properties adminProperties() {
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        return properties;
    }

    private static void awaitAssignment(String group) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        try (Admin admin = Admin.create(adminProperties())) {
            while (System.nanoTime() < deadline) {
                var description = admin.describeConsumerGroups(List.of(group)).all().get().get(group);
                boolean assigned = description.members().stream()
                        .anyMatch(member -> !member.assignment().topicPartitions().isEmpty());
                if (assigned) {
                    return;
                }
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("the discount request listener got no partitions within 30 s");
    }
}
