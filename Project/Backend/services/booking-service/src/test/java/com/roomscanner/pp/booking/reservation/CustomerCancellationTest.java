package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** PP-05 (contract §4.7) on real databases. Requests and answers are the contract's JSON, written by hand. */
class CustomerCancellationTest extends BookingDatabasesTestSupport {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);
    private BookingFixture seeded;

    @BeforeEach
    void seedAPaidBookingWithItsNights() {
        emptyAllTables();
        seeded = pending(shard, SHARD_2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "APPROVED"})
    void theCustomerCancelsTheirBooking(String from) throws Exception {
        shard.update("UPDATE booking SET status = ?", from);

        JsonNode answer = send(request());

        assertThat(answer).isEqualTo(JSON.readTree("""
                {"data": {"bookingId": "%1$s", "reservationVersion": 2, "bookingStatus": "CANCELLED_BY_CUSTOMER",
                 "payment": {"paymentProvider": "PAYPAL", "cpPaymentId": "pay-%1$s", "status": "SUCCEEDED",
                  "captureReference": "cap-%1$s", "releaseReference": null, "refundReference": null,
                  "returnPayoutReference": null, "returnPayoutStatus": "PENDING", "payoutReference": null}}}
                """.formatted(seeded.booking())));
        assertThat(shard.queryForMap("SELECT status, cancelled_by, cancellation_reason FROM booking")).isEqualTo(Map.of(
                "status", "CANCELLED_BY_CUSTOMER", "cancelled_by", "CUSTOMER", "cancellation_reason", "Plans changed"));
        assertThat(shard.queryForObject("SELECT actor FROM booking_status_history WHERE version = 2", String.class))
                .isEqualTo("CUSTOMER");
        assertThat(shard.queryForObject("SELECT reason_code FROM payment_operation", String.class))
                .isEqualTo("CUSTOMER_CANCELLED");
        assertCancelledOnce();
    }

    @Test
    void aResendGetsTheFirstAnswerEvenAfterTheBookingChangedAgain() throws Exception {
        JsonNode first = send(request());
        shard.update("UPDATE booking SET version = 3");
        shard.update("UPDATE payment_operation SET status = 'SUCCEEDED'");

        assertThat(send(request())).isEqualTo(first);
        assertCancelledOnce();
    }

    @RepeatedTest(5)
    void twoAttemptsAtTheSameTimeGetTheSameAnswer() throws Exception {
        List<JsonNode> answers = together(() -> send(request()), () -> send(request()));

        assertThat(answers.getFirst().has("data")).isTrue();
        assertThat(answers.getLast()).isEqualTo(answers.getFirst());
        assertCancelledOnce();
    }

    /** The other booking is on the same shard. */
    @Test
    void theSameCancellationWithOtherContentIsAConflict() throws Exception {
        send(request());
        BookingFixture other = pending(shard, SHARD_2);

        for (var changed : List.of(request().put("bookingId", other.booking().toString()),
                request().put("customerId", "c-other"), request().put("reason", "Another reason"),
                request().putNull("reason"))) {
            assertRefused(send(changed), "IDEMPOTENCY_CONFLICT", false);
        }
        assertThat(status(other)).isEqualTo("PENDING");
        assertCancelledOnce();
    }

    @ParameterizedTest
    @CsvSource({"customerId, c-other, NOT_BOOKING_OWNER", "platformId, platform-x, BOOKING_NOT_FOUND",
            "bookingId, 7b1c6c1e-3f0e-4a70-9d5e-0d6a3b0c9f11, BOOKING_NOT_FOUND", "bookingId, b-1, BOOKING_NOT_FOUND"})
    void aBookingThatIsNotTheirsIsRefused(String field, String value, String code) throws Exception {
        assertRefused(send(request().put(field, value)), code, false);
        assertUnchanged();
    }

    /** Two cancellation IDs are two requests: the second one comes too late, and nothing is freed or paid again. */
    @Test
    void aBookingThatIsAlreadyCancelledIsRefused() throws Exception {
        send(request());

        JsonNode second = request().put("cancellationId", "c-2");
        assertRefused(send(second), "BOOKING_NOT_CANCELLABLE", false);
        assertRefused(send(second), "BOOKING_NOT_CANCELLABLE", false);
        assertCancelledOnce();
    }

    @Test
    void theCheckInDayIsTooLate() throws Exception {
        shard.update("UPDATE booking SET check_in = (now() AT TIME ZONE property_timezone)::date");

        assertRefused(send(request()), "BOOKING_NOT_CANCELLABLE", false);
        assertUnchanged();
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"  \"", "missing"})
    void theReasonIsOptional(String reason) throws Exception {
        ObjectNode request = request();
        if (reason.equals("missing")) {
            request.remove("reason");
        } else {
            request.set("reason", JSON.readTree(reason));
        }

        assertThat(send(request).has("data")).isTrue();
        assertThat(shard.queryForObject("SELECT cancellation_reason FROM booking", String.class)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancellationId", "platformId", "bookingId", "customerId"})
    void everyIdentifierIsRequired(String field) throws Exception {
        for (var invalid : List.of(request().putNull(field), request().put(field, " "), request().put(field, 5),
                request().put(field, "a\0b"), request().put(field, "x".repeat(129)))) {
            assertRefused(send(invalid), "VALIDATION_ERROR", false);
        }
        assertUnchanged();
    }

    /** CP counts an emoji as one character. It resends a refused reason for ever, so the limits must be the same. */
    @Test
    void aReasonOf500CharactersWithAnEmojiIsAccepted() throws Exception {
        String reason = "x".repeat(499) + "\uD83D\uDE00";
        assertThat(send(request().put("reason", reason)).has("data")).isTrue();
        assertThat(shard.queryForObject("SELECT cancellation_reason FROM booking", String.class)).isEqualTo(reason);
    }

    @Test
    void escrowMoneyThatCpStillHoldsIsRefunded() throws Exception {
        shard.update("UPDATE payment SET status = 'CAPTURED_HELD'");

        assertThat(send(request()).at("/data/payment/status").asText()).isEqualTo("REFUND_PENDING");
        assertThat(shard.queryForMap("SELECT type, reason_code FROM payment_operation"))
                .isEqualTo(Map.of("type", "REFUND", "reason_code", "CUSTOMER_CANCELLED"));
    }

    @RepeatedTest(5)
    void theCustomerAndTheReceptionistAtTheSameTimeCancelOnce() throws Exception {
        var codec = new EnvelopeCodec();
        var outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, codec);
        var moneyReturn = new MoneyReturn(codec);
        var receptionist = new ReceptionistBookingService(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST),
                outcomes, new BookingCancellation(moneyReturn, outcomes), moneyReturn);
        List<String> results = together(() -> send(request()).at("/data/bookingStatus").asText(), () -> {
            try {
                return receptionist.cancel(seeded.provider(), seeded.booking(), "Closed").bookingStatus();
            } catch (BookingRefused refusal) {
                assertThat(refusal.code()).isEqualTo("BOOKING_NOT_CANCELLABLE");
                return "";
            }
        });

        assertThat(results).containsExactlyInAnyOrder(status(seeded), "");
        assertThat(count("booking_status_history WHERE version = 2")).isOne();
        assertThat(count("payment_operation")).isOne();
        assertThat(count("outbox_event")).isEqualTo(2);
        assertThat(count("room_inventory_day WHERE reserved_quantity = 0")).isEqualTo(2);
    }

    @Test
    void aReasonThatCannotBeStoredIsInvalid() throws Exception {
        for (var invalid : List.of(request().put("reason", "x".repeat(501)), request().put("reason", "a\0b"),
                request().put("reason", 5))) {
            assertRefused(send(invalid), "VALIDATION_ERROR", false);
        }
        assertUnchanged();
    }

    /** Also the stored answer: without it, a resend after a lost reply would be refused. */
    @Test
    void ifTheAnswerCannotBeStoredNothingChangesAndCpMayAskAgain() throws Exception {
        shard.execute("ALTER TABLE cancellation_command ADD CONSTRAINT no_rows CHECK (false) NOT VALID");
        try {
            assertRefused(send(request()), "TEMPORARILY_UNAVAILABLE", true);
        } finally {
            shard.execute("ALTER TABLE cancellation_command DROP CONSTRAINT no_rows");
        }
        assertUnchanged();
        assertThat(send(request()).has("data")).isTrue();
        assertCancelledOnce();
    }

    private static BookingFixture pending(JdbcTemplate shard, ShardId id) {
        BookingFixture made = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, id);
        shard.update("UPDATE booking SET check_in = current_date + 10, check_out = current_date + 12 WHERE booking_id = ?",
                made.booking());
        shard.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity, reserved_quantity)
                SELECT room_id, check_in + night, branch_id, 3, 1 FROM booking, generate_series(0, 1) AS night
                WHERE booking_id = ?
                """, made.booking());
        return made;
    }

    private ObjectNode request() {
        return JSON.createObjectNode().put("cancellationId", "c-1").put("platformId", "platform-14")
                .put("bookingId", seeded.booking().toString()).put("customerId", "c-9").put("reason", "Plans changed");
    }

    /** A new instance each time, as after a restart. */
    private static JsonNode send(JsonNode payload) {
        var codec = new EnvelopeCodec();
        var service = new CustomerCancellation(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST),
                new BookingCancellation(new MoneyReturn(codec), new BookingOutcomes(DATABASES_UNDER_TEST, codec)));
        return JSON.valueToTree(service.handlePayload(payload));
    }

    private static <T> List<T> together(Callable<T> first, Callable<T> second) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var answers = pool.invokeAll(List.of(first, second).stream().map(call -> (Callable<T>) () -> {
                start.await(5, TimeUnit.SECONDS);
                return call.call();
            }).toList(), 15, TimeUnit.SECONDS);
            return List.of(answers.get(0).get(), answers.get(1).get());
        }
    }

    private static void assertRefused(JsonNode answer, String code, boolean retryable) {
        assertThat(answer.has("data")).isFalse();
        assertThat(answer.at("/error/code").asText()).isEqualTo(code);
        assertThat(answer.at("/error/retryable").asBoolean()).isEqualTo(retryable);
    }

    private void assertCancelledOnce() {
        assertThat(status(seeded)).isEqualTo("CANCELLED_BY_CUSTOMER");
        assertThat(count("booking_status_history WHERE version = 2")).isOne();
        assertThat(count("cancellation_command")).isOne();
        assertThat(count("payment_operation")).isOne();
        assertThat(count("outbox_event")).isEqualTo(2); // CP-01 and PP-09
        assertThat(shard.queryForList("""
                SELECT d.reserved_quantity FROM room_inventory_day d JOIN booking b USING (room_id) WHERE b.booking_id = ?
                """, Integer.class, seeded.booking())).containsExactly(0, 0);
    }

    private void assertUnchanged() {
        assertThat(status(seeded)).isEqualTo("PENDING");
        assertThat(count("cancellation_command")).isZero();
        assertThat(count("payment_operation")).isZero();
        assertThat(count("outbox_event")).isZero();
        assertThat(count("room_inventory_day WHERE reserved_quantity = 1")).isEqualTo(2);
    }

    private String status(BookingFixture made) {
        return shard.queryForObject("SELECT status FROM booking WHERE booking_id = ?", String.class, made.booking());
    }

    private int count(String table) {
        return shard.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
