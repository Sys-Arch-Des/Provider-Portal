package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.quote.CustomerMembership.Tier;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/**
 * CP-04 and PP-DISCOUNT-QUOTE over a real Kafka with the service's own configuration, so one reply listener reads both
 * reply topics. The fake CP and Discount Service write the contract's JSON by hand and use nothing from pp-messaging,
 * so a wrong topic, type or field on our side is not mirrored by the test.
 */
@SpringBootTest(properties = "eureka.client.enabled=false")
class MembershipKafkaTest extends BookingDatabasesTestSupport {

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<JsonNode> REQUESTS = new CopyOnWriteArrayList<>();
    private static final UUID PACKAGE = UUID.randomUUID();
    private static volatile boolean running = true;
    private static Thread cp;

    static {
        KAFKA.start();
        createTopics();
    }

    @Autowired
    private MembershipClient memberships;
    @Autowired
    private DiscountClient discounts;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        BookingDatabaseProperties properties = properties();
        registry.add("booking.databases.directory.url", () -> properties.directory().url());
        registry.add("booking.databases.directory.username", () -> properties.directory().username());
        registry.add("booking.databases.directory.password", () -> properties.directory().password());
        for (int i = 0; i < properties.shards().size(); i++) {
            BookingDatabaseProperties.ShardConnection shard = properties.shards().get(i);
            registry.add("booking.databases.shards[%d].id".formatted(i), shard::id);
            registry.add("booking.databases.shards[%d].url".formatted(i), shard::url);
            registry.add("booking.databases.shards[%d].username".formatted(i), shard::username);
            registry.add("booking.databases.shards[%d].password".formatted(i), shard::password);
        }
    }

    private static void createTopics() {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic("rs.cp.customer.request", 3, (short) 1),
                    new NewTopic("rs.cp.customer.response", 3, (short) 1),
                    new NewTopic("pp.discount.request", 1, (short) 1),
                    new NewTopic("pp.discount.response", 1, (short) 1))).all().get();
        } catch (Exception e) {
            throw new IllegalStateException("Could not create the topics", e);
        }
    }

    @BeforeAll
    static void startCp() {
        cp = Thread.ofPlatform().daemon().name("fake-cp").start(MembershipKafkaTest::answerRequests);
    }

    @AfterAll
    static void stopCp() throws InterruptedException {
        running = false;
        cp.join(5_000);
    }

    private static void answerRequests() {
        try (var consumer = new KafkaConsumer<>(Map.<String, Object>of("bootstrap.servers", KAFKA.getBootstrapServers(),
                "auto.offset.reset", "earliest"),
                new StringDeserializer(), new StringDeserializer());
             var producer = new KafkaProducer<>(Map.<String, Object>of("bootstrap.servers",
                     KAFKA.getBootstrapServers()), new StringSerializer(), new StringSerializer())) {
            // Assigned by hand: no group join, so CP answers from the first request on.
            var partitions = new ArrayList<TopicPartition>();
            IntStream.range(0, 3).forEach(n -> partitions.add(new TopicPartition("rs.cp.customer.request", n)));
            partitions.add(new TopicPartition("pp.discount.request", 0));
            consumer.assign(partitions);
            while (running) {
                for (var record : consumer.poll(Duration.ofMillis(100))) {
                    JsonNode request = JSON.readTree(record.value());
                    REQUESTS.add(request);
                    if (record.topic().equals("pp.discount.request")) {
                        producer.send(new ProducerRecord<>("pp.discount.response", record.key(), """
                                {"messageId": "%s", "correlationId": "%s", "type": "discount.quote.response",
                                 "timestamp": "2026-12-22T02:00:00Z", "attempt": 1, "payload": {"data": {
                                 "roomId": %s, "providerId": %s, "discountPackageId": "%s", "discountPercent": 10.00}}}
                                """.formatted(UUID.randomUUID(), request.path("correlationId").asText(),
                                request.at("/payload/roomId"), request.at("/payload/providerId"), PACKAGE)));
                        continue;
                    }
                    String payload = payloadFor(request.at("/payload/customerId").asText());
                    if (payload != null) {
                        producer.send(new ProducerRecord<>("rs.cp.customer.response", record.key(), """
                                {"messageId": "%s", "correlationId": "%s", "type": "membership.get.response",
                                 "timestamp": "2026-12-22T02:00:00Z", "attempt": %d, "payload": %s}
                                """.formatted(UUID.randomUUID(), request.path("correlationId").asText(),
                                request.path("attempt").asInt(), payload)));
                    }
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static String payloadFor(String customer) {
        return switch (customer) {
            case "c-premium" -> """
                    {"data": {"customerId": "c-premium", "membership": "PREMIUM", "premiumUntil": "2027-11-27T02:00:00Z"}}""";
            case "c-unknown" -> """
                    {"error": {"code": "CUSTOMER_NOT_FOUND", "message": "Customer not found", "retryable": false}}""";
            default -> null; // silent
        };
    }

    private static List<JsonNode> requestsFor(String customer) {
        return REQUESTS.stream().filter(r -> customer.equals(r.at("/payload/customerId").asText())).toList();
    }

    @Test
    void cpAnswersWithTheMembership() {
        assertThat(memberships.lookUp("c-premium")).isEqualTo(
                new CustomerMembership("c-premium", Tier.PREMIUM, Instant.parse("2027-11-27T02:00:00Z")));
        assertThat(requestsFor("c-premium")).singleElement().satisfies(request -> {
            assertThat(request.path("type").asText()).isEqualTo("membership.get.request");
            assertThat(request.path("attempt").asInt()).isEqualTo(1);
        });
    }

    @Test
    void discountAnswersWithThePackage() {
        UUID room = UUID.randomUUID();
        UUID provider = UUID.randomUUID();
        var found = discounts.lookUp(room, provider);
        assertThat(found.discountPackageId()).isEqualTo(PACKAGE);
        assertThat(found.discountPercent()).isEqualByComparingTo("10");
    }

    @Test
    void anUnknownCustomerIsRejected() {
        assertThatThrownBy(() -> memberships.lookUp("c-unknown")).isInstanceOfSatisfying(QuoteRejected.class,
                rejected -> assertThat(rejected.code()).isEqualTo("CUSTOMER_NOT_FOUND"));
    }

    @Test
    void aSilentCpGetsOneRequestAndTheQuoteIsUnavailable() throws InterruptedException {
        assertThatThrownBy(() -> memberships.lookUp("c-silent")).isInstanceOf(QuoteUnavailable.class);

        Thread.sleep(4_000); // a D1 resend would go out 5 s after the first send; 2 s have already passed
        assertThat(requestsFor("c-silent")).hasSize(1);
    }
}
