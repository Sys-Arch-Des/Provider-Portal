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
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Machine 4 creates no topic by itself, and CP adds the payment topics later than the booking ones. Until then a
 * cancellation must still reach CP, and its money return must wait instead of being lost.
 */
class MissingPaymentTopicTest extends BookingDatabasesTestSupport {

    private static final String OUTCOMES = "rs.pp.booking.outcome";
    private static final String PAYMENTS = "rs.cp.payment.command.request";

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);

    @Test
    void theOutcomesArriveWithoutThePaymentTopicAndTheMoneyReturnFollowsOnceItExists() throws Exception {
        emptyAllTables();
        BookingFixture cancelled = pendingWithNights();
        BookingFixture approved = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_1);
        try (var kafka = new KafkaContainer("apache/kafka:4.1.1").withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")) {
            kafka.start();
            create(kafka, "rs.pp.booking.request", "rs.pp.booking.response", OUTCOMES, "rs.cp.customer.response",
                    "pp.discount.response", "pp.room.events");
            try (var booking = startService(kafka.getBootstrapServers()); var cp = consumer(kafka)) {
                cp.subscribe(List.of(OUTCOMES));
                assertThat(post(booking, cancelled, "cancel", "{\"reason\": \"Closed\", \"expectedStatus\": \"PENDING\"}"))
                        .isEqualTo(200);
                Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> failedSends() > 0);
                assertThat(post(booking, approved, "approve", "")).isEqualTo(200); // while the money return is stuck

                assertThat(read(cp, 2)).extracting(ConsumerRecord::key)
                        .containsExactlyInAnyOrder(cancelled.booking().toString(), approved.booking().toString());
                assertThat(waiting()).containsExactly(PAYMENTS);

                create(kafka, PAYMENTS);
                cp.subscribe(List.of(PAYMENTS));
                var request = read(cp, 1);
                assertThat(request).hasSize(1);
                String operation = shard.queryForObject("SELECT operation_id::text FROM payment_operation", String.class);
                assertThat(request.getFirst().key()).isEqualTo(operation);
                assertThat(new ObjectMapper().readTree(request.getFirst().value()).at("/payload/bookingId").asText())
                        .isEqualTo(cancelled.booking().toString());
                Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> waiting().isEmpty());
            }
        }
    }

    private BookingFixture pendingWithNights() {
        BookingFixture made = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_1);
        shard.update("UPDATE booking SET check_in = current_date + 10, check_out = current_date + 11");
        shard.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity, reserved_quantity)
                SELECT room_id, check_in, branch_id, 3, 1 FROM booking
                """);
        return made;
    }

    private int failedSends() {
        return shard.queryForObject("SELECT coalesce(max(publish_attempts), 0) FROM outbox_event WHERE topic = ?", Integer.class,
                PAYMENTS);
    }

    private List<String> waiting() {
        return shard.queryForList("SELECT topic FROM outbox_event WHERE published_at IS NULL", String.class);
    }

    private static void create(KafkaContainer kafka, String... topics) throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            admin.createTopics(Stream.of(topics).map(name -> new NewTopic(name, 3, (short) 1)).toList())
                    .all().get(30, TimeUnit.SECONDS);
        }
    }

    private static KafkaConsumer<String, String> consumer(KafkaContainer kafka) {
        return new KafkaConsumer<>(Map.of("bootstrap.servers", kafka.getBootstrapServers(), "group.id", "rs.cp.test",
                "auto.offset.reset", "earliest"), new StringDeserializer(), new StringDeserializer());
    }

    /** Waits for this many messages, and one second more for any that should not come. */
    private static List<ConsumerRecord<String, String>> read(KafkaConsumer<String, String> cp, int expected) {
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> {
            cp.poll(Duration.ofMillis(200)).forEach(records::add);
            return records.size() >= expected;
        });
        cp.poll(Duration.ofSeconds(1)).forEach(records::add);
        return records;
    }

    private static int post(ConfigurableApplicationContext booking, BookingFixture made, String action, String body)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:%s/api/v1/bookings/%s/%s".formatted(
                        booking.getEnvironment().getProperty("local.server.port"), made.booking(), action)))
                .header("X-Provider-Id", made.provider().toString()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try (var http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }
}
