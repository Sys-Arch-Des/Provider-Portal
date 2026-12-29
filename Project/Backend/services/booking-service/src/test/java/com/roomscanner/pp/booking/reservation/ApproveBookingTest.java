package com.roomscanner.pp.booking.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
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
import com.roomscanner.pp.booking.shard.ShardUnavailableException;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/** {@code POST /api/v1/bookings/{bookingId}/approve} on real databases. */
class ApproveBookingTest extends BookingDatabasesTestSupport {

    private record Answer(int status, JsonNode body) {
        String error() {
            return body.at("/error/code").asText();
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);
    private final MockMvc http = instance();
    private BookingFixture seeded;

    @BeforeEach
    void seedAPaidBooking() {
        emptyAllTables();
        seeded = BookingFixture.pending(DATABASES_UNDER_TEST.directory(), shard, SHARD_2);
    }

    @Test
    void approvingChangesTheBookingItsHistoryAndTellsCpOnce() throws Exception {
        // Not the time zone of the team's computers, so a query that ignores the property's zone fails here.
        shard.update("UPDATE booking SET property_timezone = 'America/New_York'");
        Answer answer = approve(http, seeded.provider(), seeded.booking());

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo(JSON.readTree("""
                {"bookingId": "%s", "bookingStatus": "APPROVED", "reservationVersion": 2}
                """.formatted(seeded.booking())));
        assertThat(shard.queryForMap("""
                SELECT status, version, approved_at IS NOT NULL AS stamped, updated_at = approved_at AS updated,
                    review_eligible_from = '2027-01-10T00:00:00-05:00' AS review_from_local_midnight FROM booking
                """)).containsEntry("status", "APPROVED").containsEntry("version", 2).containsEntry("stamped", true)
                .containsEntry("updated", true).containsEntry("review_from_local_midnight", true);
        assertThat(shard.queryForMap("SELECT * FROM booking_status_history WHERE version = 2"))
                .containsEntry("change_kind", "STATUS").containsEntry("from_status", "PENDING")
                .containsEntry("to_status", "APPROVED").containsEntry("actor", "RECEPTIONIST");
        JsonNode event = JSON.readTree(shard.queryForObject("SELECT payload::text FROM outbox_event", String.class));
        assertThat(event.at("/payload/status").asText()).isEqualTo("APPROVED");
        assertThat(event.at("/payload/reservationVersion").asInt()).isEqualTo(2);
        assertThat(event.at("/payload/reviewEligibilityStatus").asText()).isEqualTo("ELIGIBLE");
    }

    @Test
    void aRepeatedApprovalIsRefusedAndChangesNothing() throws Exception {
        approve(http, seeded.provider(), seeded.booking());
        Answer second = approve(http, seeded.provider(), seeded.booking());
        assertThat(second.status()).isEqualTo(409);
        assertThat(second.error()).isEqualTo("BOOKING_NOT_PENDING");
        assertApprovedOnce();
    }

    @Test
    void twoInstancesApprovingAtTheSameTimeChangeItOnce() throws Exception {
        MockMvc other = instance();
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var answers = pool.invokeAll(List.<Callable<Answer>>of(
                    () -> approveTogether(start, http), () -> approveTogether(start, other)), 15, TimeUnit.SECONDS);
            assertThat(List.of(answers.get(0).get().status(), answers.get(1).get().status()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertApprovedOnce();
    }

    @Test
    void anotherProviderGetsTheSameAnswerAsForABookingThatDoesNotExist() throws Exception {
        Answer unknown = approve(http, seeded.provider(), UUID.randomUUID());
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(unknown.error()).isEqualTo("BOOKING_NOT_FOUND");

        assertThat(approve(http, UUID.randomUUID(), seeded.booking())).isEqualTo(unknown);
        assertUnchanged("PENDING");
        // Also when the booking could not be approved anyway: the reason must not give it away.
        shard.update("UPDATE booking SET status = 'CANCELLED_BY_CUSTOMER'");
        assertThat(approve(http, UUID.randomUUID(), seeded.booking())).isEqualTo(unknown);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER", "COMPLETED"})
    void aBookingThatIsNotPendingIsRefused(String status) throws Exception {
        shard.update("UPDATE booking SET status = ?", status);
        Answer answer = approve(http, seeded.provider(), seeded.booking());
        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.error()).isEqualTo("BOOKING_NOT_PENDING");
        assertUnchanged(status);
    }

    /** The payload of contract §4.9: everything the customer paid, in the currency they paid in. */
    @Test
    void approvingAnEscrowBookingAsksCpToReleaseTheMoney() throws Exception {
        shard.update("UPDATE payment SET status = 'CAPTURED_HELD', gateway_amount = 11000, gateway_currency = 'EUR'");

        assertThat(approve(http, seeded.provider(), seeded.booking()).status()).isEqualTo(200);

        Map<String, Object> stored = shard.queryForMap("SELECT * FROM payment_operation");
        String id = stored.get("operation_id").toString();
        JsonNode request = message("rs.cp.payment.command.request");
        assertThat(request.path("payload")).isEqualTo(JSON.readTree("""
                {"operationId": "%1$s", "idempotencyKey": "pp-booking-%2$s-release-v1", "orderId": "o-%2$s",
                 "bookingId": "%2$s", "cpPaymentId": "pay-%2$s", "paymentProvider": "PAYPAL", "operation": "RELEASE",
                 "sourceAccountOwner": null, "providerId": "%3$s", "originalCaptureReference": "cap-%2$s",
                 "amount": {"amount": 11000, "currency": "EUR"}, "reasonCode": "PROVIDER_APPROVED"}
                """.formatted(id, seeded.booking(), seeded.provider())));
        assertThat(request.path("correlationId").asText()).isEqualTo(id);
        assertThat(stored).containsEntry("type", "RELEASE").containsEntry("status", "PENDING")
                .containsEntry("idempotency_key", "pp-booking-" + seeded.booking() + "-release-v1")
                .containsEntry("amount", 11000L).containsEntry("currency", "EUR")
                .containsEntry("reason_code", "PROVIDER_APPROVED").containsEntry("attempts", 1);
        // Asking changes nothing about the payment (contract §4.11, R14).
        JsonNode event = message("rs.pp.booking.outcome");
        assertThat(event.at("/payload/status").asText()).isEqualTo("APPROVED");
        assertThat(event.at("/payload/payment/status").asText()).isEqualTo("CAPTURED_HELD");
        assertThat(event.at("/payload/payment/releaseReference").isNull()).isTrue();
    }

    @Test
    void aFreeEscrowBookingIsApprovedWithoutARelease() throws Exception {
        shard.update("UPDATE payment SET status = 'CAPTURED_HELD', base_amount = 0, gateway_amount = 0");
        approve(http, seeded.provider(), seeded.booking());
        assertThat(count("payment_operation")).isZero();
        assertApprovedOnce();
    }

    /** Better no approval than one where the provider never gets the money. */
    @Test
    void ifTheReleaseCannotBeStoredTheEscrowBookingStaysPending() throws Exception {
        shard.update("UPDATE payment SET status = 'CAPTURED_HELD'");
        shard.execute("ALTER TABLE payment_operation ADD CONSTRAINT no_rows CHECK (false)");
        try {
            assertThat(approve(http, seeded.provider(), seeded.booking()).status()).isEqualTo(503);
        } finally {
            shard.execute("ALTER TABLE payment_operation DROP CONSTRAINT no_rows");
        }
        assertUnchanged("PENDING");
        assertThat(approve(http, seeded.provider(), seeded.booking()).status()).isEqualTo(200);
    }

    @Test
    void aBookingWhosePaymentIsUnclearIsRefused() throws Exception {
        shard.update("UPDATE payment SET status = 'UNKNOWN_REQUIRES_RECONCILIATION'");
        Answer answer = approve(http, seeded.provider(), seeded.booking());
        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.error()).isEqualTo("PAYMENT_NOT_RECEIVED");
        assertUnchanged("PENDING");
    }

    @Test
    void ifTheMessageCannotBeStoredTheApprovalIsRolledBackAndCanBeRepeated() throws Exception {
        shard.execute("ALTER TABLE outbox_event ADD CONSTRAINT no_events CHECK (false)");
        try {
            Answer answer = approve(http, seeded.provider(), seeded.booking());
            assertThat(answer.status()).isEqualTo(503);
            assertThat(answer.body().at("/error/retryable").asBoolean()).isTrue();
        } finally {
            shard.execute("ALTER TABLE outbox_event DROP CONSTRAINT no_events");
        }
        assertUnchanged("PENDING");
        assertThat(approve(http, seeded.provider(), seeded.booking()).status()).isEqualTo(200);
    }

    @Test
    void aRequestWithoutAProviderOrWithABadIdIsRefused() throws Exception {
        var noProvider = http.perform(post("/api/v1/bookings/{id}/approve", seeded.booking())).andReturn().getResponse();
        assertThat(noProvider.getStatus()).isEqualTo(401);
        var badId = http.perform(post("/api/v1/bookings/b-1/approve").header("X-Provider-Id", seeded.provider()))
                .andReturn().getResponse();
        assertThat(badId.getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(badId.getContentAsString()).at("/error/code").asText()).isEqualTo("VALIDATION_ERROR");
        assertUnchanged("PENDING");
    }

    static List<RuntimeException> databaseFailures() {
        return List.of(new CannotCreateTransactionException("no connection"), new ShardUnavailableException(SHARD_2),
                new QueryTimeoutException("no answer"));
    }

    @ParameterizedTest
    @MethodSource("databaseFailures")
    void aDatabaseFailureAsksTheReceptionistToTryAgain(RuntimeException failure) throws Exception {
        MockMvc failing = instance(mock(ReceptionistBookingApi.class, call -> {
            throw failure;
        }));
        Answer answer = approve(failing, seeded.provider(), seeded.booking());
        assertThat(answer.status()).isEqualTo(503);
        assertThat(answer.error()).isEqualTo("TEMPORARILY_UNAVAILABLE");
    }

    @Test
    void theMoneyIsCheckedAsItIsAfterWaitingForTheLock() throws Exception {
        var tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
        try (var pool = Executors.newSingleThreadExecutor()) {
            var waiting = tx.execute(status -> {
                shard.queryForList("SELECT 1 FROM booking FOR UPDATE");
                shard.update("UPDATE payment SET status = 'UNKNOWN_REQUIRES_RECONCILIATION'");
                var approval = pool.submit(() -> approve(http, seeded.provider(), seeded.booking()));
                Awaitility.await().atMost(Duration.ofSeconds(1)).pollInterval(Duration.ofMillis(10)).until(() ->
                        DATABASES_UNDER_TEST.shard(SHARD_2).queryForObject(
                                "SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class) > 0);
                return approval;
            });
            assertThat(waiting.get(10, TimeUnit.SECONDS).error()).isEqualTo("PAYMENT_NOT_RECEIVED");
        }
        assertUnchanged("PENDING");
    }

    private static MockMvc instance() {
        var outcomes = new BookingOutcomes(DATABASES_UNDER_TEST, new EnvelopeCodec());
        var moneyReturn = new MoneyReturn(new EnvelopeCodec());
        return instance(new ReceptionistBookingService(DATABASES_UNDER_TEST, new ShardRouter(DATABASES_UNDER_TEST),
                outcomes, new BookingCancellation(moneyReturn, outcomes), moneyReturn));
    }

    private static MockMvc instance(ReceptionistBookingApi service) {
        return MockMvcBuilders.standaloneSetup(new BookingController(service))
                .setControllerAdvice(new ApiExceptionHandler()).build();
    }

    private Answer approveTogether(CyclicBarrier start, MockMvc instance) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        return approve(instance, seeded.provider(), seeded.booking());
    }

    private static Answer approve(MockMvc instance, UUID provider, UUID booking) throws Exception {
        var response = instance.perform(post("/api/v1/bookings/{id}/approve", booking).header("X-Provider-Id", provider))
                .andReturn().getResponse();
        return new Answer(response.getStatus(), JSON.readTree(response.getContentAsString()));
    }

    private void assertApprovedOnce() {
        assertThat(shard.queryForObject("SELECT version FROM booking", Integer.class)).isEqualTo(2);
        assertThat(count("booking_status_history")).isEqualTo(2);
        assertThat(count("outbox_event")).isOne(); // CP-01 only: with pay-now, no money moves
        assertThat(count("payment_operation")).isZero();
    }

    private void assertUnchanged(String status) {
        assertThat(shard.queryForMap("SELECT status, version FROM booking"))
                .containsEntry("status", status).containsEntry("version", 1);
        assertThat(count("booking_status_history")).isOne();
        assertThat(count("outbox_event")).isZero();
        assertThat(count("payment_operation")).isZero();
    }

    /** The only message for this topic. */
    private JsonNode message(String topic) throws Exception {
        return JSON.readTree(shard.queryForObject("SELECT payload::text FROM outbox_event WHERE topic = ?", String.class, topic));
    }

    private int count(String table) {
        return shard.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
