package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

/** CP's answers to a money return over a real Kafka, in the JSON of contract §4.9, read by the whole Booking service. */
class MoneyReturnKafkaTest extends BookingDatabasesTestSupport {

    private static final String ACKNOWLEDGEMENTS = "rs.pp.payment.command.response";
    private static final String RESULTS = "rs.pp.payment.command.result";
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    private static ConfigurableApplicationContext booking;
    private static KafkaProducer<String, String> cp;

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private BookingFixture cancelled;
    private ReceptionistBookingService receptionist;
    private String operation;

    @BeforeAll
    static void start() throws Exception {
        KAFKA.start();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of("rs.pp.booking.request", "rs.pp.booking.response", "rs.pp.booking.outcome",
                            "rs.cp.customer.response", "pp.discount.response", "pp.room.events",
                            "rs.cp.payment.command.request", ACKNOWLEDGEMENTS, RESULTS).stream()
                    .map(name -> new NewTopic(name, 1, (short) 1)).toList()).all().get(30, TimeUnit.SECONDS);
        }
        emptyAllTables(); // the outbox may hold rows of another test class
        booking = startService(KAFKA.getBootstrapServers(), "--booking.money-returns.check=PT1S");
        cp = new KafkaProducer<>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()), new StringSerializer(),
                new StringSerializer());
    }

    @AfterAll
    static void stop() {
        cp.close();
        booking.close();
        KAFKA.stop();
    }

    @BeforeEach
    void aCancelledBooking() {
        emptyAllTables();
        cancelled = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_1);
        shard.update("UPDATE booking SET check_in = current_date + 10, check_out = current_date + 11");
        shard.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity, reserved_quantity)
                SELECT room_id, check_in, branch_id, 3, 1 FROM booking
                """);
        var outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec());
        var moneyReturn = new MoneyReturn(new EnvelopeCodec());
        receptionist = new ReceptionistBookingService(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST), outcomes,
                new BookingCancellation(moneyReturn, outcomes), moneyReturn);
        receptionist.cancel(cancelled.provider(), cancelled.booking(), "Closed", "PENDING");
        operation = shard.queryForObject("SELECT operation_id::text FROM payment_operation", String.class);
    }

    @Test
    void theFinalResultSettlesTheReturnAfterAPendingAcknowledgement() {
        acknowledge("PENDING", "null");
        sendResult("SUCCEEDED");
        sendResult("SUCCEEDED"); // Kafka or CP may deliver it twice

        awaitStatus("SUCCEEDED");
        assertThat(shard.queryForObject("SELECT return_payout_reference FROM payment", String.class))
                .isEqualTo("PAYOUT-ITEM-1");
        awaitTheNextMessage();
        assertThat(shard.queryForObject("SELECT version FROM booking", Integer.class)).isEqualTo(3);
    }

    @Test
    void theFinalResultSettlesAnEscrowReleaseToo() {
        shard.update("DELETE FROM payment_operation");
        shard.update("UPDATE booking SET status = 'PENDING'");
        shard.update("UPDATE payment SET status = 'CAPTURED_HELD'");
        receptionist.approve(cancelled.provider(), cancelled.booking());
        operation = shard.queryForObject("SELECT operation_id::text FROM payment_operation", String.class);

        acknowledge("PENDING", "null");
        sendResult("SUCCEEDED");

        awaitStatus("SUCCEEDED");
        assertThat(shard.queryForMap("SELECT status, release_reference FROM payment"))
                .isEqualTo(Map.of("status", "CAPTURED_HELD", "release_reference", "PAYOUT-ITEM-1"));
        assertThat(setAside()).isEmpty();
    }

    /** After a resend, CP answers with what it has stored, which can be the final status. */
    @Test
    void aFinalAcknowledgementSettlesTheReturnToo() {
        acknowledge("SUCCEEDED", "\"PAYOUT-ITEM-1\"");

        awaitStatus("SUCCEEDED");
    }

    @Test
    void aRefusedRequestKeepsTheReturnOpen() {
        send(ACKNOWLEDGEMENTS, "payment.operation.acknowledged",
                "{\"error\": {\"code\": \"IDEMPOTENCY_CONFLICT\", \"message\": \"other content\", \"retryable\": false}}");
        awaitTheNextMessage();

        assertThat(status()).isEqualTo("PENDING");
        assertThat(setAside()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"status\": \"SUCCEEDED\"}", "{\"operationId\": \"op-1\", \"idempotencyKey\": \"k\", \"status\": \"FAILED\"}"})
    void aResultThatCannotBeReadIsSetAsideAndTheNextOneIsHandled(String payload) {
        send(RESULTS, "payment.operation.result", payload);
        sendResult("SUCCEEDED");

        awaitStatus("SUCCEEDED");
        assertThat(setAside()).singleElement().satisfies(row -> assertThat(row).containsEntry("topic", RESULTS));
    }

    /** The database answers too late, so the connection is cut. CP sends a result once, so it must not be lost. */
    @Test
    void aResultWaitsForADatabaseThatDoesNotAnswer() {
        new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource())).executeWithoutResult(status -> {
            shard.queryForList("SELECT 1 FROM booking FOR UPDATE");
            sendResult("SUCCEEDED");
            pause(Duration.ofSeconds(4)); // longer than the service waits for an answer (2 s)
        });

        awaitStatus("SUCCEEDED");
        assertThat(setAside()).isEmpty();
        assertThat(shard.queryForObject("SELECT version FROM booking", Integer.class)).isEqualTo(3);
    }

    /** The service itself looks for open returns. CP's answer to the second request then settles this one. */
    @Test
    void aReturnWithoutAnAnswerIsSentToCpAgain() {
        await().atMost(Duration.ofSeconds(20)).until(() -> requestsSent() == 1);
        shard.update("UPDATE payment_operation SET updated_at = now() - interval '61 seconds'");

        await().atMost(Duration.ofSeconds(20)).until(() -> requestsSent() == 2);
        acknowledge("SUCCEEDED", "\"PAYOUT-ITEM-1\"");
        awaitStatus("SUCCEEDED");
    }

    private int requestsSent() {
        return shard.queryForObject("""
                SELECT count(*) FROM outbox_event
                WHERE topic = 'rs.cp.payment.command.request' AND published_at IS NOT NULL
                """, Integer.class);
    }

    private void acknowledge(String status, String reference) {
        send(ACKNOWLEDGEMENTS, "payment.operation.acknowledged", """
                {"data": {"operationId": "%s", "idempotencyKey": "%s", "status": "%s",
                 "providerOperationReference": %s, "failureCode": null}}
                """.formatted(operation, key(), status, reference));
    }

    private void sendResult(String status) {
        send(RESULTS, "payment.operation.result", """
                {"operationId": "%s", "idempotencyKey": "%s", "orderId": "o-%3$s", "bookingId": "%3$s",
                 "cpPaymentId": "pay-%3$s", "paymentProvider": "PAYPAL", "providerId": "%4$s",
                 "providerOperationReference": "PAYOUT-ITEM-1", "amount": 12000, "currency": "USD", "status": "%5$s",
                 "failureCode": null, "completedAt": "2026-12-28T10:00:05Z"}
                """.formatted(operation, key(), cancelled.booking(), cancelled.provider(), status));
    }

    private void send(String topic, String type, String payload) {
        cp.send(new ProducerRecord<>(topic, operation, """
                {"messageId": "%s", "correlationId": "%s", "type": "%s", "timestamp": "2026-12-28T10:00:05Z",
                 "payload": %s}""".formatted(UUID.randomUUID(), operation, type, payload)));
        cp.flush();
    }

    /** Sends a broken message to both topics. Once both are set aside, everything before them was handled too. */
    private void awaitTheNextMessage() {
        for (String topic : List.of(ACKNOWLEDGEMENTS, RESULTS)) {
            cp.send(new ProducerRecord<>(topic, "marker", "marker"));
        }
        cp.flush();
        await().atMost(Duration.ofSeconds(20)).until(() -> count("record_key = 'marker'") == 2);
    }

    private void awaitStatus(String status) {
        await().atMost(Duration.ofSeconds(30)).until(() -> status().equals(status));
    }

    private String status() {
        return shard.queryForObject("SELECT status FROM payment_operation", String.class);
    }

    private List<Map<String, Object>> setAside() {
        return DATABASES_UNDER_TEST.directory()
                .queryForList("SELECT topic, error FROM room_event_failure WHERE record_key <> 'marker'");
    }

    private int count(String condition) {
        return DATABASES_UNDER_TEST.directory()
                .queryForObject("SELECT count(*) FROM room_event_failure WHERE " + condition, Integer.class);
    }

    private String key() {
        return shard.queryForObject("SELECT idempotency_key FROM payment_operation", String.class);
    }

    private static void pause(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
