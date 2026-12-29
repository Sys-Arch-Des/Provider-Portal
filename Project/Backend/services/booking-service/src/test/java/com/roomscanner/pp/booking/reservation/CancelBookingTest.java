package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** {@code POST /api/v1/bookings/{bookingId}/cancel} on real databases. */
class CancelBookingTest extends BookingDatabasesTestSupport {

    private record Answer(int status, JsonNode body) {
        String error() {
            return body.at("/error/code").asText();
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);
    private final MockMvc http = instance();
    private BookingFixture seeded;

    /**
     * Two rooms for three nights, starting ten days from now. Of the five rooms, another booking has one on every night,
     * also on the night before and after this stay, and a quote holds one.
     */
    @BeforeEach
    void seedAPaidBookingWithItsNights() {
        emptyAllTables();
        seeded = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_2);
        shard.update("UPDATE booking SET check_in = current_date + 10, check_out = current_date + 13, quantity = 2");
        shard.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity, held_quantity, reserved_quantity)
                SELECT room_id, check_in + day, branch_id, 5, 1, CASE WHEN day BETWEEN 0 AND 2 THEN 3 ELSE 1 END
                FROM booking, generate_series(-1, 3) AS day
                """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "APPROVED"})
    void cancellingChangesTheBookingFreesItsNightsAndTellsCpOnce(String from) throws Exception {
        shard.update("UPDATE booking SET status = ?", from);

        Answer answer = cancel(seeded.provider(), seeded.booking(), "  A pipe burst.  ", from);

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo(JSON.readTree("""
                {"bookingId": "%s", "bookingStatus": "CANCELLED_BY_PROVIDER", "reservationVersion": 2}
                """.formatted(seeded.booking())));
        assertThat(shard.queryForMap("""
                SELECT status, version, cancelled_by, cancellation_reason, cancelled_at IS NOT NULL AS stamped,
                    updated_at = cancelled_at AS updated FROM booking
                """)).isEqualTo(Map.of("status", "CANCELLED_BY_PROVIDER", "version", 2, "cancelled_by", "RECEPTIONIST",
                "cancellation_reason", "A pipe burst.", "stamped", true, "updated", true));
        assertThat(shard.queryForMap("SELECT * FROM booking_status_history WHERE version = 2"))
                .containsEntry("change_kind", "STATUS").containsEntry("from_status", from)
                .containsEntry("to_status", "CANCELLED_BY_PROVIDER").containsEntry("actor", "RECEPTIONIST");
        assertNightsFreedOnce();
        JsonNode event = message("rs.pp.booking.outcome");
        assertThat(event.at("/payload/status").asText()).isEqualTo("CANCELLED_BY_PROVIDER");
        assertThat(event.at("/payload/reservationVersion").asInt()).isEqualTo(2);
        assertThat(event.at("/payload/reviewEligibilityStatus").asText()).isEqualTo("NOT_ELIGIBLE");
        assertThat(event.at("/payload/payment/returnPayoutStatus").asText()).isEqualTo("PENDING");
    }

    /**
     * The payload of contract §4.9. The customer paid in another currency than the room's price, and the money goes back
     * as it was paid. Escrow money is refunded by CP, so no provider account is named.
     */
    @ParameterizedTest
    @CsvSource({"SUCCEEDED, RETURN_PAYOUT, '\"PP_PROVIDER_ACCOUNT\"', PENDING", "CAPTURED_HELD, REFUND, null, NOT_REQUIRED"})
    void cancellingAsksCpToReturnTheMoney(String payment, String operation, String accountOwner, String returnPayout)
            throws Exception {
        shard.update("UPDATE payment SET status = ?, gateway_amount = 11000, gateway_currency = 'EUR'", payment);

        assertThat(cancel(seeded.provider(), seeded.booking(), "Closed").status()).isEqualTo(200);

        Map<String, Object> stored = shard.queryForMap("SELECT * FROM payment_operation");
        String id = stored.get("operation_id").toString();
        JsonNode request = message("rs.cp.payment.command.request");
        assertThat(request.path("payload")).isEqualTo(JSON.readTree("""
                {"operationId": "%1$s", "idempotencyKey": "pp-booking-%2$s-return-v1", "orderId": "o-%2$s",
                 "bookingId": "%2$s", "cpPaymentId": "pay-%2$s", "paymentProvider": "PAYPAL", "operation": "%3$s",
                 "sourceAccountOwner": %4$s, "providerId": "%5$s", "originalCaptureReference": "cap-%2$s",
                 "amount": {"amount": 11000, "currency": "EUR"}, "reasonCode": "PROVIDER_CANCELLED"}
                """.formatted(id, seeded.booking(), operation, accountOwner, seeded.provider())));
        assertThat(request.path("type").asText()).isEqualTo("payment.operation.request");
        assertThat(request.path("attempt").asInt()).isEqualTo(1);
        assertThat(request.path("correlationId").asText()).isEqualTo(id);
        assertThat(shard.queryForObject("SELECT aggregate_id FROM outbox_event WHERE topic = 'rs.cp.payment.command.request'",
                String.class)).isEqualTo(id);
        assertThat(stored).containsEntry("type", operation).containsEntry("status", "PENDING")
                .containsEntry("idempotency_key", "pp-booking-" + seeded.booking() + "-return-v1")
                .containsEntry("amount", 11000L).containsEntry("currency", "EUR")
                .containsEntry("reason_code", "PROVIDER_CANCELLED").containsEntry("attempts", 1);
        assertThat(stored.get("payload_hash").toString()).matches("[0-9a-f]{64}");
        assertThat(message("rs.pp.booking.outcome").at("/payload/payment/returnPayoutStatus").asText())
                .isEqualTo(returnPayout);
    }

    @Test
    void aFreeBookingIsCancelledWithoutAMoneyReturn() throws Exception {
        shard.update("UPDATE payment SET base_amount = 0, gateway_amount = 0");

        assertThat(cancel(seeded.provider(), seeded.booking(), "Closed").status()).isEqualTo(200);

        assertThat(count("payment_operation")).isZero();
        assertThat(count("outbox_event")).isOne();
        assertThat(message("rs.pp.booking.outcome").at("/payload/payment/returnPayoutStatus").asText())
                .isEqualTo("NOT_REQUIRED");
    }

    /** Better no cancellation than one where nobody returns the money. */
    @ParameterizedTest
    @ValueSource(strings = {"status = 'UNKNOWN_REQUIRES_RECONCILIATION'", "gateway_amount = 0"})
    void aPaymentThatCannotBeReturnedStopsTheCancel(String payment) throws Exception {
        shard.update("UPDATE payment SET " + payment);

        assertThat(cancel(seeded.provider(), seeded.booking(), "Closed").status()).isEqualTo(503);
        assertUnchanged("PENDING");
    }

    @Test
    void aRepeatedCancelIsRefusedAndFreesNothingMore() throws Exception {
        cancel(seeded.provider(), seeded.booking(), "Closed");
        Answer second = cancel(seeded.provider(), seeded.booking(), "Closed");

        assertThat(second.status()).isEqualTo(409);
        assertThat(second.error()).isEqualTo("BOOKING_CHANGED");
        assertCancelledOnce(2);
    }

    @RepeatedTest(5)
    void twoInstancesCancellingAtTheSameTimeFreeTheNightsOnce() throws Exception {
        assertThat(together(() -> cancel(instance(), "One"), () -> cancel(instance(), "Two")))
                .containsExactlyInAnyOrder(200, 409);
        assertCancelledOnce(2);
    }

    /** The receptionist's list still shows a new request, but a colleague has approved it. */
    @Test
    void decliningFromAnOldListDoesNotCancelAnApprovedBooking() throws Exception {
        shard.update("UPDATE booking SET status = 'APPROVED'");

        Answer answer = cancel(seeded.provider(), seeded.booking(), "Full", "PENDING");

        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.error()).isEqualTo("BOOKING_CHANGED");
        assertUnchanged("APPROVED");
    }

    /** Both saw a new request. The one that comes second finds a booking that has changed. */
    @RepeatedTest(5)
    void ofADeclineAndAnApprovalAtTheSameTimeOnlyOneSucceeds() throws Exception {
        List<Integer> answers = together(() -> cancel(instance(), "Closed"), () -> approve(instance()));

        assertThat(answers).containsExactlyInAnyOrder(200, 409);
        if (answers.getFirst() == 200) {
            assertCancelledOnce(2);
        } else {
            assertThat(shard.queryForMap("SELECT status, version FROM booking"))
                    .isEqualTo(Map.of("status", "APPROVED", "version", 2));
            assertThat(count("payment_operation")).isZero();
            assertThat(reserved()).containsExactly(1, 3, 3, 3, 1);
        }
    }

    /** Escrow: the release is asked for before the refund, or not at all (contract §4.11). */
    @RepeatedTest(5)
    void anEscrowApprovalAtTheSameTimeNeverAsksForTheReleaseAfterTheRefund() throws Exception {
        shard.update("UPDATE payment SET status = 'CAPTURED_HELD'");

        List<Integer> answers = together(() -> cancel(instance(), "Closed"), () -> approve(instance()));

        assertThat(answers).containsExactlyInAnyOrder(200, 409);
        boolean approvedFirst = answers.getLast() == 200;
        assertThat(requestsToCp()).containsExactly(approvedFirst ? "RELEASE" : "REFUND");
        if (approvedFirst) { // the receptionist now sees the approval and cancels it on purpose
            assertThat(cancel(seeded.provider(), seeded.booking(), "Closed", "APPROVED").status()).isEqualTo(200);
            assertThat(requestsToCp()).containsExactly("RELEASE", "REFUND");
        }
        assertThat(shard.queryForObject("SELECT status FROM payment", String.class)).isEqualTo("REFUND_PENDING");
        assertNightsFreedOnce();
    }

    private List<String> requestsToCp() {
        return shard.queryForList("""
                SELECT payload -> 'payload' ->> 'operation' FROM outbox_event
                WHERE topic = 'rs.cp.payment.command.request' ORDER BY seq
                """, String.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER", "COMPLETED"})
    void aBookingThatIsOverIsRefused(String status) throws Exception {
        shard.update("UPDATE booking SET status = ?", status);

        Answer answer = cancel(seeded.provider(), seeded.booking(), "Closed", status);

        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.error()).isEqualTo("BOOKING_NOT_CANCELLABLE");
        assertUnchanged(status);
    }

    /**
     * Check-in is tomorrow on the calendar that is furthest behind (UTC-12). On the one that is furthest ahead (UTC+14)
     * that day has always started, so only the property's own time zone gives both answers.
     */
    @ParameterizedTest
    @CsvSource({"Etc/GMT+12, 200", "Pacific/Kiritimati, 409"})
    void theLastMomentIsTheEndOfTheDayBeforeCheckInAtTheProperty(String timeZone, int status) throws Exception {
        shard.update("DELETE FROM room_inventory_day");
        shard.update("""
                UPDATE booking SET property_timezone = ?, check_in = (now() AT TIME ZONE 'Etc/GMT+12')::date + 1,
                    check_out = (now() AT TIME ZONE 'Etc/GMT+12')::date + 2
                """, timeZone);
        shard.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity, reserved_quantity)
                SELECT room_id, check_in, branch_id, 5, 2 FROM booking
                """);

        assertThat(cancel(seeded.provider(), seeded.booking(), "Closed").status()).isEqualTo(status);
    }

    @Test
    void anotherProviderGetsTheSameAnswerAsForABookingThatDoesNotExist() throws Exception {
        Answer unknown = cancel(seeded.provider(), UUID.randomUUID(), "Closed");
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(unknown.error()).isEqualTo("BOOKING_NOT_FOUND");

        assertThat(cancel(UUID.randomUUID(), seeded.booking(), "Closed")).isEqualTo(unknown);
        assertUnchanged("PENDING");
        // Also when it could not be cancelled anyway: the reason must not give it away.
        shard.update("UPDATE booking SET status = 'COMPLETED'");
        assertThat(cancel(UUID.randomUUID(), seeded.booking(), "Closed")).isEqualTo(unknown);
    }

    static List<String> invalidBodies() {
        return List.of("", "not json", "{}", "{\"reason\": null, \"expectedStatus\": \"PENDING\"}",
                "{\"reason\": \"  \", \"expectedStatus\": \"PENDING\"}",
                "{\"reason\": \"a\\u0000b\", \"expectedStatus\": \"PENDING\"}",
                "{\"reason\": \"" + "x".repeat(501) + "\", \"expectedStatus\": \"PENDING\"}",
                "{\"reason\": \"Closed\"}", "{\"reason\": \"Closed\", \"expectedStatus\": null}");
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    void aCancelWithoutAValidReasonAndTheExpectedStatusIsRefused(String body) throws Exception {
        Answer answer = send(http, seeded.provider(), seeded.booking(), body);

        assertThat(answer.status()).isEqualTo(400);
        assertThat(answer.error()).isEqualTo("VALIDATION_ERROR");
        assertUnchanged("PENDING");
    }

    /** An emoji is one character, although Java stores it as two. */
    @Test
    void aReasonOf500CharactersIsAccepted() throws Exception {
        assertThat(cancel(seeded.provider(), seeded.booking(), "x".repeat(499) + "\uD83D\uDE00").status()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"outbox_event", "booking_status_history", "payment_operation"})
    void ifAnythingCannotBeStoredNothingChangesAndItCanBeRepeated(String table) throws Exception {
        shard.execute("ALTER TABLE " + table + " ADD CONSTRAINT no_rows CHECK (false) NOT VALID");
        try {
            Answer answer = cancel(seeded.provider(), seeded.booking(), "Closed");
            assertThat(answer.status()).isEqualTo(503);
            assertThat(answer.body().at("/error/retryable").asBoolean()).isTrue();
        } finally {
            shard.execute("ALTER TABLE " + table + " DROP CONSTRAINT no_rows");
        }
        assertUnchanged("PENDING");
        assertThat(cancel(seeded.provider(), seeded.booking(), "Closed").status()).isEqualTo(200);
    }

    @Test
    void aMissingNightStopsTheCancelInsteadOfFreeingOnlySome() throws Exception {
        shard.update("DELETE FROM room_inventory_day d USING booking b WHERE d.stay_date = b.check_in");

        assertThat(cancel(seeded.provider(), seeded.booking(), "Closed").status()).isEqualTo(503);

        assertThat(shard.queryForObject("SELECT status FROM booking", String.class)).isEqualTo("PENDING");
        assertThat(reserved()).containsExactly(1, 3, 3, 1);
    }

    private static MockMvc instance() {
        var outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec());
        var moneyReturn = new MoneyReturn(new EnvelopeCodec());
        return MockMvcBuilders.standaloneSetup(new BookingController(new ReceptionistBookingService(DATABASES_UNDER_TEST,
                        new ShardRouter(DATABASES_UNDER_TEST), outcomes, new BookingCancellation(moneyReturn, outcomes), moneyReturn)))
                .setControllerAdvice(new ApiExceptionHandler()).build();
    }

    private Answer cancel(UUID provider, UUID booking, String reason) throws Exception {
        return cancel(provider, booking, reason, "PENDING");
    }

    private Answer cancel(UUID provider, UUID booking, String reason, String expectedStatus) throws Exception {
        return send(http, provider, booking, body(reason, expectedStatus));
    }

    private int cancel(MockMvc instance, String reason) throws Exception {
        return send(instance, seeded.provider(), seeded.booking(), body(reason, "PENDING")).status();
    }

    private static String body(String reason, String expectedStatus) throws Exception {
        return JSON.writeValueAsString(Map.of("reason", reason, "expectedStatus", expectedStatus));
    }

    private int approve(MockMvc instance) throws Exception {
        return instance.perform(post("/api/v1/bookings/{id}/approve", seeded.booking())
                .header("X-Provider-Id", seeded.provider())).andReturn().getResponse().getStatus();
    }

    private static Answer send(MockMvc instance, UUID provider, UUID booking, String body) throws Exception {
        var response = instance.perform(post("/api/v1/bookings/{id}/cancel", booking).header("X-Provider-Id", provider)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        return new Answer(response.getStatus(), JSON.readTree(response.getContentAsString()));
    }

    /** Runs both at the same moment and gives their answers in this order. */
    private static List<Integer> together(Callable<Integer> first, Callable<Integer> second) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var answers = pool.invokeAll(List.of(first, second).stream().map(call -> (Callable<Integer>) () -> {
                start.await(5, TimeUnit.SECONDS);
                return call.call();
            }).toList(), 15, TimeUnit.SECONDS);
            return List.of(answers.get(0).get(), answers.get(1).get());
        }
    }

    private void assertCancelledOnce(int version) {
        assertThat(shard.queryForMap("SELECT status, version FROM booking"))
                .isEqualTo(Map.of("status", "CANCELLED_BY_PROVIDER", "version", version));
        assertThat(count("booking_status_history")).isEqualTo(version);
        assertThat(count("outbox_event")).isEqualTo(version); // one CP-01 per change after version 1, and one PP-09
        assertThat(count("payment_operation")).isOne();
        assertNightsFreedOnce();
    }

    private void assertUnchanged(String status) {
        assertThat(shard.queryForMap("SELECT status, version FROM booking"))
                .isEqualTo(Map.of("status", status, "version", 1));
        assertThat(count("booking_status_history")).isOne();
        assertThat(count("outbox_event")).isZero();
        assertThat(count("payment_operation")).isZero();
        assertThat(reserved()).containsExactly(1, 3, 3, 3, 1);
    }

    /** Only this booking's two rooms, only on its own nights. The held rooms stay held. */
    private void assertNightsFreedOnce() {
        assertThat(reserved()).containsExactly(1, 1, 1, 1, 1);
        assertThat(shard.queryForList("SELECT DISTINCT held_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(1);
    }

    private List<Integer> reserved() {
        return shard.queryForList("SELECT reserved_quantity FROM room_inventory_day ORDER BY stay_date", Integer.class);
    }

    /** The only message for this topic. */
    private JsonNode message(String topic) throws Exception {
        return JSON.readTree(shard.queryForObject("SELECT payload::text FROM outbox_event WHERE topic = ?", String.class, topic));
    }

    private int count(String table) {
        return shard.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
