package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class BookingOutcomesTest extends BookingDatabasesTestSupport {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);
    private final TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
    private final BookingOutcomes outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec());
    private BookingFixture seeded;

    @BeforeEach
    void seedABooking() {
        emptyAllTables();
        seeded = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_2);
    }

    /** The JSON is written by hand from CP contract §8.11, with every field. */
    @Test
    void theSnapshotIsAsInTheContract() throws Exception {
        tx.executeWithoutResult(status -> {
            approve();
            outcomes.enqueue(SHARD_2, seeded.booking());
        });

        var row = shard.queryForMap("SELECT event_id::text, aggregate_id, topic, payload::text FROM outbox_event");
        assertThat(row).containsEntry("aggregate_id", seeded.booking().toString())
                .containsEntry("topic", "rs.pp.booking.outcome");
        JsonNode event = JSON.readTree((String) row.get("payload"));
        assertThat(event.path("type").asText()).isEqualTo("booking.outcome.changed");
        assertThat(event.path("messageId").asText()).isEqualTo(row.get("event_id"));
        assertThat(event.path("correlationId").asText()).isNotBlank(); // CP refuses an envelope without one
        assertThat(event.path("payload")).isEqualTo(JSON.readTree("""
                {"bookingId": "%1$s", "orderId": "o-%1$s", "customerId": "c-9", "platformId": "platform-14",
                 "providerId": "%2$s", "branchId": "%3$s", "reservationVersion": 2, "status": "APPROVED",
                 "reviewEligibleFrom": "2027-01-09T17:00:00Z", "reviewEligibilityStatus": "ELIGIBLE",
                 "propertyTimeZone": "Asia/Ho_Chi_Minh",
                 "payment": {"paymentProvider": "PAYPAL", "cpPaymentId": "pay-%1$s", "status": "SUCCEEDED",
                    "captureReference": "cap-%1$s", "releaseReference": null, "refundReference": null,
                    "returnPayoutReference": null, "returnPayoutStatus": "NOT_REQUIRED", "payoutReference": null},
                 "updatedAt": "2026-12-26T03:00:00Z"}
                """.formatted(seeded.booking(), seeded.provider(), seeded.branch())));
    }

    /** Four different references and two operations, so a mixed-up column or the wrong operation is seen. */
    @Test
    void theMoneyOfACompletedBookingIsReportedFieldByField() throws Exception {
        shard.update("UPDATE booking SET status = 'COMPLETED', version = 3");
        shard.update("""
                UPDATE payment SET release_reference = 'release-1', refund_reference = 'refund-1',
                    return_payout_reference = 'return-1', payout_reference = 'payout-1'
                """);
        addOperation("RETURN_PAYOUT", "FAILED", "2026-12-26T01:00:00Z");
        addOperation("RELEASE", "SUCCEEDED", "2026-12-26T02:00:00Z");
        tx.executeWithoutResult(status -> outcomes.enqueue(SHARD_2, seeded.booking()));

        JsonNode payload = JSON.readTree(
                shard.queryForObject("SELECT payload::text FROM outbox_event", String.class)).path("payload");
        assertThat(payload.path("reviewEligibilityStatus").asText()).isEqualTo("ELIGIBLE");
        assertThat(payload.path("payment")).isEqualTo(JSON.readTree("""
                {"paymentProvider": "PAYPAL", "cpPaymentId": "pay-%1$s", "status": "SUCCEEDED",
                 "captureReference": "cap-%1$s", "releaseReference": "release-1", "refundReference": "refund-1",
                 "returnPayoutReference": "return-1", "returnPayoutStatus": "FAILED", "payoutReference": "payout-1"}
                """.formatted(seeded.booking())));
    }

    private void addOperation(String type, String status, String createdAt) {
        shard.update("""
                INSERT INTO payment_operation (operation_id, payment_id, idempotency_key, type, status, amount, currency,
                    reason_code, payload_hash, created_at)
                SELECT gen_random_uuid(), payment_id, ?, ?, ?, 12000, 'USD', 'PROVIDER_CANCELLED', repeat('c', 64),
                    ?::timestamptz FROM payment
                """, type + "-1", type, status, createdAt);
    }

    @Test
    void aRolledBackChangeSendsNothing() {
        tx.executeWithoutResult(status -> {
            approve();
            outcomes.enqueue(SHARD_2, seeded.booking());
            status.setRollbackOnly();
        });
        assertThat(events()).isZero();
        assertThat(shard.queryForObject("SELECT version FROM booking", Integer.class)).isOne();
    }

    @Test
    void aSnapshotOutsideTheTransactionOfItsChangeIsRefused() {
        assertThatThrownBy(() -> outcomes.enqueue(SHARD_2, seeded.booking())).isInstanceOf(IllegalStateException.class);
        assertThat(events()).isZero();
    }

    private void approve() {
        shard.update("""
                UPDATE booking SET status = 'APPROVED', version = 2, review_eligible_from = '2027-01-10T00:00:00+07:00',
                    updated_at = '2026-12-26T03:00:00Z' WHERE booking_id = ?
                """, seeded.booking());
    }

    private int events() {
        return shard.queryForObject("SELECT count(*) FROM outbox_event", Integer.class);
    }
}
