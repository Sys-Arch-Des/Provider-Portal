package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

/** CP-01 over a real Kafka, sent by the whole Booking service. The test reads the topic as CP does. */
class BookingOutcomeKafkaTest extends BookingDatabasesTestSupport {

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ConfigurableApplicationContext booking;
    private static KafkaConsumer<String, String> cp;

    @BeforeAll
    static void start() throws Exception {
        KAFKA.start();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of("rs.pp.booking.request", "rs.pp.booking.response", "rs.pp.booking.outcome",
                            "rs.cp.customer.response", "pp.discount.response", "pp.room.events").stream()
                    .map(name -> new NewTopic(name, 3, (short) 1)).toList()).all().get(30, TimeUnit.SECONDS);
        }
        emptyAllTables(); // the outbox may hold rows of another test class
        booking = startService(KAFKA.getBootstrapServers());
        cp = new KafkaConsumer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers(), "group.id", "rs.cp.test",
                "auto.offset.reset", "earliest"), new StringDeserializer(), new StringDeserializer());
        cp.subscribe(List.of("rs.pp.booking.outcome"));
    }

    @AfterAll
    static void stop() {
        cp.close();
        booking.close();
        KAFKA.stop();
    }

    @BeforeEach
    void empty() {
        emptyAllTables();
    }

    @Test
    void cpGetsEveryVersionOnceInOrderFromEachShard() throws Exception {
        BookingFixture first = pending(SHARD_1);
        BookingFixture second = pending(SHARD_2);
        for (int change = 0; change < 3; change++) {
            nextVersion(SHARD_1, first);
            nextVersion(SHARD_2, second);
        }

        List<ConsumerRecord<String, String>> records = read(6);

        assertThat(versions(records, first)).containsExactly(2, 3, 4);
        assertThat(versions(records, second)).containsExactly(2, 3, 4);
        for (var record : records) {
            JsonNode event = JSON.readTree(record.value());
            assertThat(event.path("type").asText()).isEqualTo("booking.outcome.changed");
            assertThat(event.path("correlationId").asText()).isNotBlank();
        }
    }

    /** Over HTTP, as the Gateway calls it. The second click must not reach CP. */
    @Test
    void anApprovalReachesCpOnce() throws Exception {
        BookingFixture made = pending(SHARD_2);
        assertThat(approve(made)).isEqualTo(200);
        assertThat(approve(made)).isEqualTo(409);

        var records = read(1);
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().key()).isEqualTo(made.booking().toString());
        JsonNode payload = JSON.readTree(records.getFirst().value()).path("payload");
        assertThat(payload.path("bookingId").asText()).isEqualTo(made.booking().toString());
        assertThat(payload.path("status").asText()).isEqualTo("APPROVED");
        assertThat(payload.path("reservationVersion").asInt()).isEqualTo(2);
    }

    private static int approve(BookingFixture made) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:%s/api/v1/bookings/%s/approve"
                        .formatted(booking.getEnvironment().getProperty("local.server.port"), made.booking())))
                .header("X-Provider-Id", made.provider().toString()).POST(HttpRequest.BodyPublishers.noBody()).build();
        try (var http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    /** Waits for this many messages, and one second more for any that should not come. */
    private static List<ConsumerRecord<String, String>> read(int expected) {
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> {
            cp.poll(Duration.ofMillis(200)).forEach(records::add);
            return records.size() >= expected;
        });
        cp.poll(Duration.ofSeconds(1)).forEach(records::add);
        return records;
    }

    private static BookingFixture pending(ShardId id) {
        return BookingFixture.pending(DATABASES_UNDER_TEST.directory(), DATABASES_UNDER_TEST.shard(id), id);
    }

    private static void nextVersion(ShardId id, BookingFixture made) {
        JdbcTemplate shard = DATABASES_UNDER_TEST.shard(id);
        // The service's own bean has its own pools, so this test uses one on the pool of its transaction.
        var outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec());
        new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource())).executeWithoutResult(status -> {
            shard.update("UPDATE booking SET version = version + 1 WHERE booking_id = ?", made.booking());
            outcomes.enqueue(id, made.booking());
        });
    }

    /** The versions of one booking in the order CP reads them; all are in one partition because the key is the booking. */
    private static List<Integer> versions(List<ConsumerRecord<String, String>> records, BookingFixture made)
            throws Exception {
        List<Integer> versions = new ArrayList<>();
        for (var record : records) {
            if (record.key().equals(made.booking().toString())) {
                versions.add(JSON.readTree(record.value()).at("/payload/reservationVersion").asInt());
            }
        }
        return versions;
    }
}
