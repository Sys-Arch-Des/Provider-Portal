package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** PP-10 (contract §4.4) against a hold of two rooms for two nights on shard 2, next to another customer's hold of one. */
class HoldReleaseTest extends BookingDatabasesTestSupport {
    private static final EnvelopeCodec CODEC = new EnvelopeCodec();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final LocalDate ARRIVAL = LocalDate.of(2027, 1, 10);

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);
    private final TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private QuoteHoldWriter.Hold hold;

    @BeforeEach
    void twoHolds() {
        emptyAllTables();
        DATABASES_UNDER_TEST.directory().update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 2)", branch);
        shard.update("""
                INSERT INTO room_snapshot (room_id, branch_id, provider_id, name, status, bookable, quantity, capacity,
                    price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Double', 'ACTIVE', true, 4, 2, 12000, 'USD', 'UTC', 1)
                """, room, branch, UUID.randomUUID());
        hold = hold("qr-1", "c-1", 2);
        hold("qr-other", "c-2", 1);
    }

    private QuoteHoldWriter.Hold hold(String quoteRequestId, String customer, int rooms) {
        var made = new QuoteHoldWriter(shard).hold(branch, new QuoteRequest(quoteRequestId, customer, "platform-14",
                room.toString(), ARRIVAL, ARRIVAL.plusDays(2), rooms, rooms, 0), QuoteDiscount.STANDARD);
        DATABASES_UNDER_TEST.directory().update("""
                INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('QUOTE', ?, ?, 2)
                """, made.quoteId(), branch);
        return made;
    }

    private ObjectNode request() {
        return JSON.createObjectNode().put("quoteId", hold.quoteId().toString()).put("quoteRequestId", "qr-1")
                .put("customerId", "c-1").put("reasonCode", "CUSTOMER_ABANDONED").put("idempotencyKey", "cp-release-qr-1");
    }

    private HoldExpiry holds(Instant now) {
        return new HoldExpiry(DATABASES_UNDER_TEST, Clock.fixed(now, ZoneOffset.UTC));
    }

    private HoldExpiry beforeTheDeadline() {
        return holds(hold.expiresAt().minusSeconds(1));
    }

    private HoldExpiry atTheDeadline() {
        return holds(hold.expiresAt());
    }

    /** The reply payload as it goes to CP. */
    private static JsonNode send(HoldExpiry holds, JsonNode request) {
        var release = new HoldRelease(new ShardRouter(DATABASES_UNDER_TEST), DATABASES_UNDER_TEST, holds);
        return CODEC.toTree(release.handlePayload(request));
    }

    private JsonNode send(JsonNode request) {
        return send(beforeTheDeadline(), request);
    }

    private void assertState(JsonNode reply, String state) {
        assertThat(reply).isEqualTo(JSON.createObjectNode().set("data",
                JSON.createObjectNode().put("quoteId", hold.quoteId().toString()).put("holdStatus", state)));
    }

    private String stored(String column) {
        return shard.queryForObject("SELECT " + column + " FROM booking_quote WHERE quote_id = ?", String.class, hold.quoteId());
    }

    private List<Integer> heldPerNight() {
        return shard.queryForList("SELECT held_quantity FROM room_inventory_day ORDER BY stay_date", Integer.class);
    }

    private List<Integer> reservedPerNight() {
        return shard.queryForList("SELECT reserved_quantity FROM room_inventory_day ORDER BY stay_date", Integer.class);
    }

    /** What PP-04 does with the hold, inside the caller's transaction. */
    private void convert() {
        assertThat(beforeTheDeadline().lockForPayment(shard, hold.quoteId())).isEqualTo(HoldExpiry.Decision.HELD);
        shard.update("UPDATE room_inventory_day SET held_quantity = held_quantity - 2, reserved_quantity = 2");
        shard.update("UPDATE booking_quote SET hold_status = 'CONVERTED', used_by_order_id = 'o-1' WHERE quote_id = ?",
                hold.quoteId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"CUSTOMER_ABANDONED", "ORDER_CLOSED_NO_PAYMENT", "ADMIN_ABORTED"})
    void aReleaseFreesOnlyThisHoldAndKeepsTheReason(String reason) {
        assertState(send(request().put("reasonCode", reason)), "RELEASED");
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(stored("release_reason")).isEqualTo(reason);
        assertThat(stored("released_at")).isNotNull();
    }

    @Test
    void aResendReturnsTheSameStateAndKeepsTheFirstReason() {
        send(request());
        var releasedAt = stored("released_at");
        assertState(send(request().put("reasonCode", "ADMIN_ABORTED")), "RELEASED");
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(stored("release_reason")).isEqualTo("CUSTOMER_ABANDONED");
        assertThat(stored("released_at")).isEqualTo(releasedAt);
    }

    @Test
    void theCustomerCanHoldTheSameStayAgain() {
        send(request());
        hold("qr-2", "c-1", 3);
        assertThat(heldPerNight()).containsExactly(4, 4);
    }

    @Test
    void aConvertedQuoteKeepsItsReservation() {
        tx.executeWithoutResult(status -> convert());
        assertState(send(request()), "CONVERTED");
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(reservedPerNight()).containsExactly(2, 2);
        assertThat(stored("release_reason")).isNull();
    }

    @Test
    void anExpiredQuoteStaysExpired() {
        atTheDeadline().sweep();
        var held = heldPerNight();
        assertState(send(request()), "EXPIRED");
        assertThat(heldPerNight()).isEqualTo(held);
        assertThat(stored("release_reason")).isEqualTo("EXPIRED");
    }

    @Test
    void aReleaseAtTheDeadlineExpiresTheHoldAndFreesItOnce() {
        assertState(send(atTheDeadline(), request()), "EXPIRED");
        assertState(send(atTheDeadline(), request()), "EXPIRED");
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(stored("release_reason")).isEqualTo("EXPIRED");
    }

    // ---- races: one side has the lock, the other is proved to wait for it before the first one commits

    @Test
    void aReleaseThatWaitsForAPaymentKeepsTheBooking() {
        var reply = whileTheFirstCommits(this::convert, () -> send(request()));
        assertState(reply, "CONVERTED");
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(reservedPerNight()).containsExactly(2, 2);
    }

    @Test
    void aPaymentThatWaitsForAReleaseFindsNoHold() {
        // The release joins this transaction, so its commit waits for the payment to be blocked.
        var payment = whileTheFirstCommits(() -> assertState(send(request()), "RELEASED"),
                () -> tx.execute(status -> beforeTheDeadline().lockForPayment(shard, hold.quoteId())));
        assertThat(payment).isEqualTo(HoldExpiry.Decision.QUOTE_EXPIRED);
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(reservedPerNight()).containsExactly(0, 0);
    }

    @Test
    void twoReleasesAtTheSameTimeFreeTheHoldOnce() {
        var second = whileTheFirstCommits(() -> assertState(send(request()), "RELEASED"), () -> send(request()));
        assertState(second, "RELEASED");
        assertThat(heldPerNight()).containsExactly(1, 1);
    }

    @Test
    void aReleaseThatWaitsForAnExpiryFindsTheHoldExpired() {
        var reply = whileTheFirstCommits(() -> assertThat(atTheDeadline().lock(shard, hold.quoteId()))
                .isEqualTo(HoldExpiry.Decision.QUOTE_EXPIRED), () -> send(request()));
        assertState(reply, "EXPIRED");
        assertThat(heldPerNight()).containsExactly(1, 1);
        assertThat(stored("release_reason")).isEqualTo("EXPIRED");
    }

    @Test
    void theExpiryJobSkipsAHoldThatIsBeingReleased() {
        tx.executeWithoutResult(status -> {
            assertState(send(request()), "RELEASED");
            // A sweep that waited for the lock would only give up after the 2 s socket timeout.
            CompletableFuture.runAsync(() -> atTheDeadline().sweep()).orTimeout(1500, TimeUnit.MILLISECONDS).join();
        });
        assertThat(stored("hold_status")).isEqualTo("RELEASED");
        assertThat(stored("release_reason")).isEqualTo("CUSTOMER_ABANDONED");
    }

    private <T> T whileTheFirstCommits(Runnable first, java.util.function.Supplier<T> second) {
        CompletableFuture<T> waiting = tx.execute(status -> {
            first.run();
            var other = CompletableFuture.supplyAsync(second);
            Awaitility.await().pollInSameThread().atMost(5, TimeUnit.SECONDS).until(() -> shard.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE pg_backend_pid() = ANY(pg_blocking_pids(pid)))
                    """, Boolean.class));
            return other;
        });
        return waiting.orTimeout(5, TimeUnit.SECONDS).join();
    }

    // ---- requests that release nothing

    private void assertNothingReleased(JsonNode reply, String code, boolean retryable) {
        assertThat(reply.has("data")).isFalse();
        assertThat(reply.at("/error/code").asText()).isEqualTo(code);
        assertThat(reply.at("/error/retryable").asBoolean(!retryable)).isEqualTo(retryable);
        assertThat(heldPerNight()).containsExactly(3, 3);
        assertThat(stored("hold_status")).isEqualTo("HELD");
    }

    @ParameterizedTest
    @CsvSource({"customerId, c-2", "quoteRequestId, qr-other", "quoteId, q-1", "quoteId, 00000000-0000-0000-0000-000000000001"})
    void aQuoteThatIsNotTheCustomersIsNotFound(String field, String value) {
        assertNothingReleased(send(request().put(field, value)), "QUOTE_NOT_FOUND", false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"quoteId", "quoteRequestId", "customerId", "reasonCode", "idempotencyKey"})
    void aRequestWithAMissingOrWrongFieldIsRefused(String field) {
        assertNothingReleased(send(request().without(field)), "VALIDATION_ERROR", false);
        assertNothingReleased(send(request().put(field, " ")), "VALIDATION_ERROR", false);
        assertNothingReleased(send(request().put(field, 1)), "VALIDATION_ERROR", false);
    }

    @Test
    void anUnknownReasonIsRefused() {
        assertNothingReleased(send(request().put("reasonCode", "PAYMENT_DECLINED")), "VALIDATION_ERROR", false);
    }

    @Test
    void aShardThatIsNotConfiguredIsATemporaryError() {
        DATABASES_UNDER_TEST.directory().update("UPDATE booking_locator SET shard_id = 9");
        assertNothingReleased(send(request()), "TEMPORARILY_UNAVAILABLE", true);
    }

    @Test
    void aShardThatDoesNotHaveTheQuoteIsATemporaryError() {
        DATABASES_UNDER_TEST.directory().update("UPDATE booking_locator SET shard_id = 1");
        assertNothingReleased(send(request()), "TEMPORARILY_UNAVAILABLE", true);
    }

    @Test
    void aFailedReleaseChangesNothing() {
        shard.update("DELETE FROM quote_hold_night WHERE quote_id = ? AND stay_date = ?", hold.quoteId(), ARRIVAL);
        assertNothingReleased(send(request()), "TEMPORARILY_UNAVAILABLE", true);
    }
}
