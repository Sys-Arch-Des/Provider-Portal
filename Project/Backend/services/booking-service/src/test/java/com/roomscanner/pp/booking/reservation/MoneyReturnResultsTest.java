package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.reservation.MoneyReturnResults.Result;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** What CP's final answer changes, on real databases. Each booking is cancelled the normal way first. */
class MoneyReturnResultsTest extends BookingDatabasesTestSupport {

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2); // the last one that is looked at
    private final BookingOutcomes outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec());
    private final MoneyReturnResults results = new MoneyReturnResults(DATABASES_UNDER_TEST, outcomes);
    private BookingFixture seeded;

    @BeforeEach
    void aPaidBooking() {
        emptyAllTables();
        seeded = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_2);
        shard.update("UPDATE booking SET check_in = current_date + 10, check_out = current_date + 11");
        shard.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity, reserved_quantity)
                SELECT room_id, check_in, branch_id, 3, 1 FROM booking
                """);
    }

    /** Pay-now: the customer's payment stays SUCCEEDED, only the return changes. */
    @ParameterizedTest
    @CsvSource({"SUCCEEDED, payout-1, ", "FAILED, payout-1, RECEIVER_UNREGISTERED",
            "UNSUPPORTED, , PROVIDER_ACCOUNT_NOT_REGISTERED"})
    void aFinalResultIsStoredAndCpIsToldWithTheNextVersion(String status, String reference, String failure)
            throws Exception {
        UUID operation = cancel("SUCCEEDED");

        results.apply(result(operation, status, reference, failure));

        assertThat(shard.queryForMap("SELECT status, gateway_reference, failure_code FROM payment_operation"))
                .containsEntry("status", status).containsEntry("gateway_reference", reference)
                .containsEntry("failure_code", failure);
        assertThat(shard.queryForMap("SELECT status, return_payout_reference, refund_reference FROM payment"))
                .containsEntry("status", "SUCCEEDED").containsEntry("return_payout_reference", reference)
                .containsEntry("refund_reference", null);
        assertThat(shard.queryForMap("SELECT status, version FROM booking"))
                .isEqualTo(Map.of("status", "CANCELLED_BY_PROVIDER", "version", 3));
        assertThat(shard.queryForMap("SELECT * FROM booking_status_history WHERE version = 3"))
                .containsEntry("change_kind", "PAYMENT").containsEntry("from_status", "CANCELLED_BY_PROVIDER")
                .containsEntry("to_status", "CANCELLED_BY_PROVIDER").containsEntry("actor", "SYSTEM");
        JsonNode snapshot = snapshot(3);
        assertThat(snapshot.path("status").asText()).isEqualTo("CANCELLED_BY_PROVIDER");
        assertThat(snapshot.at("/payment/status").asText()).isEqualTo("SUCCEEDED");
        assertThat(snapshot.at("/payment/returnPayoutStatus").asText()).isEqualTo(status);
        assertThat(snapshot.at("/payment/returnPayoutReference").textValue()).isEqualTo(reference);
    }

    @ParameterizedTest
    @CsvSource({"SUCCEEDED, refund-1, , REFUNDED", "FAILED, , CAPTURE_FULLY_REFUNDED, REFUND_FAILED",
            "UNSUPPORTED, , ESCROW_NOT_ENABLED, REFUND_FAILED"})
    void anEscrowRefundChangesThePaymentItself(String status, String reference, String failure, String payment)
            throws Exception {
        UUID operation = cancel("CAPTURED_HELD");
        assertThat(snapshot(2).at("/payment/status").asText()).isEqualTo("REFUND_PENDING");

        results.apply(result(operation, status, reference, failure));

        assertThat(shard.queryForMap("SELECT status, refund_reference, return_payout_reference FROM payment"))
                .containsEntry("status", payment).containsEntry("refund_reference", reference)
                .containsEntry("return_payout_reference", null);
        JsonNode snapshot = snapshot(3);
        assertThat(snapshot.at("/payment/status").asText()).isEqualTo(payment);
        assertThat(snapshot.at("/payment/refundReference").textValue()).isEqualTo(reference);
        assertThat(snapshot.at("/payment/returnPayoutStatus").asText()).isEqualTo("NOT_REQUIRED");
    }

    /** A filled releaseReference means that the provider got the money, so a failed release leaves it empty. */
    @ParameterizedTest
    @CsvSource({"SUCCEEDED, payout-1, , payout-1", "FAILED, payout-1, RECEIVER_UNREGISTERED, ",
            "UNSUPPORTED, , PROVIDER_ACCOUNT_NOT_REGISTERED, "})
    void aReleaseResultKeepsTheBookingApprovedAndTheMoneyRefundable(String status, String reference, String failure,
            String released) throws Exception {
        UUID operation = approveEscrow();

        results.apply(releaseResult(operation, status, reference, failure));
        results.apply(releaseResult(operation, status, reference, failure));

        assertThat(shard.queryForMap("SELECT status, gateway_reference, failure_code FROM payment_operation"))
                .containsEntry("status", status).containsEntry("gateway_reference", reference)
                .containsEntry("failure_code", failure);
        assertThat(shard.queryForMap("SELECT status, release_reference, refund_reference FROM payment"))
                .containsEntry("status", "CAPTURED_HELD").containsEntry("release_reference", released)
                .containsEntry("refund_reference", null);
        JsonNode snapshot = snapshot(3);
        assertThat(snapshot.path("status").asText()).isEqualTo("APPROVED");
        assertThat(snapshot.at("/payment/status").asText()).isEqualTo("CAPTURED_HELD");
        assertThat(snapshot.at("/payment/releaseReference").textValue()).isEqualTo(released);
        assertChangedOnce();

        receptionist().cancel(seeded.provider(), seeded.booking(), "Closed", "APPROVED");
        assertThat(shard.queryForList("SELECT type FROM payment_operation WHERE status = 'PENDING'", String.class))
                .containsExactly("REFUND");
    }

    /** The booking was cancelled before CP answered. The refund and the release keep separate references (§4.11). */
    @ParameterizedTest
    @CsvSource({"FAILED, , RELEASE_SUPERSEDED_BY_REFUND, ", "SUCCEEDED, payout-1, , payout-1"})
    void aReleaseResultAfterACancellationChangesOnlyTheRelease(String status, String reference, String failure,
            String released) throws Exception {
        UUID release = approveEscrow();
        receptionist().cancel(seeded.provider(), seeded.booking(), "Closed", "APPROVED");
        UUID refund = shard.queryForObject("SELECT operation_id FROM payment_operation WHERE type = 'REFUND'", UUID.class);

        results.apply(releaseResult(release, status, reference, failure));

        assertThat(shard.queryForMap("SELECT status, release_reference FROM payment"))
                .containsEntry("status", "REFUND_PENDING").containsEntry("release_reference", released);
        assertThat(snapshot(4).path("status").asText()).isEqualTo("CANCELLED_BY_PROVIDER");

        results.apply(result(refund, "SUCCEEDED", "refund-1", null));

        assertThat(shard.queryForMap("SELECT status, release_reference, refund_reference FROM payment"))
                .containsEntry("status", "REFUNDED").containsEntry("release_reference", released)
                .containsEntry("refund_reference", "refund-1");
        assertVersionAndMessages(5);
    }

    /** CP can take days to answer, and the guest may have left by then. */
    @ParameterizedTest
    @CsvSource({"SUCCEEDED, payout-1, , payout-1", "FAILED, , RECEIVER_UNREGISTERED, "})
    void aReleaseResultAfterTheStayIsStoredAndTheBookingStaysCompleted(String status, String reference, String failure,
            String released) throws Exception {
        UUID release = approveEscrow();
        shard.update("UPDATE booking SET check_in = current_date - 5, check_out = current_date - 3");
        new StayCompletion(DATABASES_UNDER_TEST, outcomes).sweep();
        assertThat(snapshot(3).path("status").asText()).isEqualTo("COMPLETED");

        results.apply(releaseResult(release, status, reference, failure));

        assertThat(shard.queryForObject("SELECT status FROM payment_operation", String.class)).isEqualTo(status);
        assertThat(shard.queryForObject("SELECT release_reference FROM payment", String.class)).isEqualTo(released);
        JsonNode snapshot = snapshot(4);
        assertThat(snapshot.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(snapshot.at("/payment/releaseReference").textValue()).isEqualTo(released);
        assertVersionAndMessages(4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "UNKNOWN_REQUIRES_RECONCILIATION", "SOMETHING_NEW"})
    void anAnswerThatIsNotFinalKeepsTheReturnPending(String status) {
        UUID operation = cancel("SUCCEEDED");

        results.apply(result(operation, status, null, null));

        assertOnlyCancelled();
    }

    @Test
    void anUnknownOperationOrAnotherKeyChangesNothing() {
        UUID operation = cancel("SUCCEEDED");

        results.apply(result(UUID.randomUUID(), "SUCCEEDED", "payout-1", null));
        results.apply(new Result(operation, "pp-booking-other-return-v1", "SUCCEEDED", "payout-1", null));

        assertOnlyCancelled();
    }

    @ParameterizedTest // the second one says the same or the opposite
    @ValueSource(strings = {"SUCCEEDED", "FAILED"})
    void onlyTheFirstFinalResultCounts(String second) {
        UUID operation = cancel("SUCCEEDED");
        results.apply(result(operation, "SUCCEEDED", "payout-1", null));

        results.apply(result(operation, second, "payout-2", null));

        assertThat(shard.queryForMap("SELECT status, gateway_reference FROM payment_operation"))
                .isEqualTo(Map.of("status", "SUCCEEDED", "gateway_reference", "payout-1"));
        assertChangedOnce();
    }

    /** CP's acknowledgement and CP-05 can both carry the final status and arrive together. */
    @RepeatedTest(5)
    void twoCopiesAtTheSameTimeCountOnce() throws Exception {
        UUID operation = cancel("SUCCEEDED");
        var start = new CyclicBarrier(2);
        Callable<Void> copy = () -> {
            start.await(5, TimeUnit.SECONDS);
            results.apply(result(operation, "SUCCEEDED", "payout-1", null));
            return null;
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (var done : pool.invokeAll(List.of(copy, copy), 15, TimeUnit.SECONDS)) {
                done.get();
            }
        }
        assertChangedOnce();
    }

    @ParameterizedTest
    @ValueSource(strings = {"outbox_event", "booking_status_history"})
    void ifAnythingCannotBeStoredNothingChangesAndItCanBeRepeated(String table) {
        UUID operation = cancel("CAPTURED_HELD");
        Result result = result(operation, "SUCCEEDED", "refund-1", null);
        shard.execute("ALTER TABLE " + table + " ADD CONSTRAINT no_rows CHECK (false) NOT VALID");
        try {
            assertThatThrownBy(() -> results.apply(result)).isInstanceOf(DataAccessException.class);
        } finally {
            shard.execute("ALTER TABLE " + table + " DROP CONSTRAINT no_rows");
        }
        assertOnlyCancelled();
        assertThat(shard.queryForObject("SELECT status FROM payment", String.class)).isEqualTo("REFUND_PENDING");

        results.apply(result);
        assertChangedOnce();
    }

    /** Pays the booking in this way, cancels it, and gives the operation that CP must answer. */
    private UUID cancel(String paymentStatus) {
        shard.update("UPDATE payment SET status = ?", paymentStatus);
        receptionist().cancel(seeded.provider(), seeded.booking(), "Closed", "PENDING");
        return shard.queryForObject("SELECT operation_id FROM payment_operation", UUID.class);
    }

    /** Approves the booking while CP holds its money, and gives the release that CP must answer. */
    private UUID approveEscrow() {
        shard.update("UPDATE payment SET status = 'CAPTURED_HELD'");
        receptionist().approve(seeded.provider(), seeded.booking());
        return shard.queryForObject("SELECT operation_id FROM payment_operation", UUID.class);
    }

    private ReceptionistBookingService receptionist() {
        var moneyReturn = new MoneyReturn(new EnvelopeCodec());
        return new ReceptionistBookingService(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST), outcomes,
                new BookingCancellation(moneyReturn, outcomes), moneyReturn);
    }

    private Result releaseResult(UUID operation, String status, String reference, String failure) {
        return new Result(operation, "pp-booking-" + seeded.booking() + "-release-v1", status, reference, failure);
    }

    private Result result(UUID operation, String status, String reference, String failure) {
        return new Result(operation, "pp-booking-" + seeded.booking() + "-return-v1", status, reference, failure);
    }

    private JsonNode snapshot(int version) throws Exception {
        return new ObjectMapper().readTree(shard.queryForObject("""
                SELECT payload ->> 'payload' FROM outbox_event
                WHERE topic = 'rs.pp.booking.outcome' AND payload -> 'payload' ->> 'reservationVersion' = ?
                """, String.class, String.valueOf(version)));
    }

    private void assertOnlyCancelled() {
        assertThat(shard.queryForMap("SELECT status, version FROM payment_operation"))
                .isEqualTo(Map.of("status", "PENDING", "version", 1));
        assertVersionAndMessages(2);
    }

    private void assertChangedOnce() {
        assertVersionAndMessages(3);
    }

    /** One history row per version, and one CP-01 per change after version 1. */
    private void assertVersionAndMessages(int version) {
        assertThat(shard.queryForObject("SELECT version FROM booking", Integer.class)).isEqualTo(version);
        assertThat(count("booking_status_history")).isEqualTo(version);
        assertThat(count("outbox_event WHERE topic = 'rs.pp.booking.outcome'")).isEqualTo(version - 1);
    }

    private int count(String table) {
        return shard.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
