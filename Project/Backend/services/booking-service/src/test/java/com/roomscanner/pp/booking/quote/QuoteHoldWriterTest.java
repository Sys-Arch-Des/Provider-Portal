package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class QuoteHoldWriterTest extends BookingDatabasesTestSupport {
    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final LocalDate arrival = LocalDate.of(2027, 1, 10);

    @BeforeEach
    void seed() {
        emptyAllTables();
        shard.update("""
                INSERT INTO room_snapshot (room_id, branch_id, provider_id, name, status, bookable, available_from,
                    available_until, quantity, capacity, price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Double', 'ACTIVE', true, ?, ?, 4, 2, 12000, 'USD', 'UTC', 1)
                """, room, branch, UUID.randomUUID(), arrival, arrival.plusDays(2));
    }

    private final QuoteHoldWriter writer = new QuoteHoldWriter(shard);

    private QuoteHoldWriter.Hold hold(String id, int quantity) {
        return hold(id, "c-1", quantity);
    }

    private QuoteHoldWriter.Hold hold(String id, String customer, int quantity) {
        var request = new QuoteRequest(id, customer, "platform-14", room.toString(),
                arrival, arrival.plusDays(3), quantity, quantity, 0);
        var price = new QuoteHoldWriter.Price("STANDARD", null, BigDecimal.ZERO, 36000L * quantity, 0, "USD");
        return writer.hold(branch, request, price);
    }

    @Test
    void persistsTheExactTenMinuteExpiryAndNightlyLedger() {
        var result = hold("first", 2);
        var stored = shard.queryForMap("""
                SELECT expires_at, expires_at - q.created_at = interval '10 minutes' AS ten_minutes,
                    q.provider_id = r.provider_id AS same_provider, hold_status, total_amount
                FROM booking_quote q JOIN room_snapshot r USING (room_id) WHERE quote_id = ?
                """, result.quoteId());
        assertThat(stored).containsEntry("ten_minutes", true).containsEntry("same_provider", true)
                .containsEntry("hold_status", "HELD").containsEntry("total_amount", 72000L);
        assertThat(((Timestamp) stored.get("expires_at")).toInstant()).isEqualTo(result.expiresAt());
        assertThat(shard.queryForList("""
                SELECT stay_date FROM quote_hold_night WHERE quote_id = ? AND room_id = ? AND quantity = 2
                ORDER BY stay_date
                """, LocalDate.class, result.quoteId(), room))
                .containsExactly(arrival, arrival.plusDays(1), arrival.plusDays(2));
    }

    @Test
    void concurrentCustomersCannotBothHoldTheLastRoom() throws Exception {
        shard.update("UPDATE room_snapshot SET quantity = 1");
        var outer = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
        try (var pool = Executors.newSingleThreadExecutor()) {
            var loser = outer.execute(status -> {
                hold("first", "c-1", 1);
                var attempt = pool.submit(() -> assertThatThrownBy(() -> hold("second", "c-2", 1))
                        .isInstanceOf(QuoteRejected.class).hasMessageContaining("free rooms"));
                // Commit only once PostgreSQL confirms the other transaction is waiting on this one.
                Awaitility.await().pollInSameThread().atMost(5, TimeUnit.SECONDS).until(() ->
                        shard.queryForObject("""
                                SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                                    WHERE pg_backend_pid() = ANY(pg_blocking_pids(pid)))
                                """, Boolean.class));
                return attempt;
            });
            loser.get(5, TimeUnit.SECONDS);
        }
        assertThat(shard.queryForList("SELECT quote_request_id FROM booking_quote", String.class))
                .containsExactly("first");
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(1, 1, 1);
        assertThat(shard.queryForObject("SELECT count(*) FROM quote_hold_night", Integer.class)).isEqualTo(3);
    }

    @Test
    void failedQuoteInsertRollsBackAllNightsAndRestoresThePreviousQuote() {
        hold("taken", "c-2", 1);
        var original = hold("original", "c-1", 1);
        // Bypass the command handler to force a real database failure after inventory was changed.
        assertThatThrownBy(() -> hold("taken", "c-1", 2)).isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("booking_quote_request_uq");
        assertThat(shard.queryForObject("SELECT quote_id FROM booking_quote WHERE customer_id = 'c-1' AND hold_status = 'HELD'",
                UUID.class)).isEqualTo(original.quoteId());
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(2, 2, 2);
        assertThat(shard.queryForObject("SELECT count(*) FROM quote_hold_night", Integer.class)).isEqualTo(6);
    }

    @Test
    void replacementCanReuseAllOfThePreviousInventory() {
        var first = hold("first", 4);
        hold("second", 3);
        assertThat(shard.queryForObject("SELECT hold_status FROM booking_quote WHERE quote_id = ?",
                String.class, first.quoteId())).isEqualTo("RELEASED");
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(3, 3, 3);
    }

    @Test
    void failedReplacementRestoresOriginalHoldAndCounters() {
        var first = hold("first", 2);
        shard.update("UPDATE room_inventory_day SET reserved_quantity = 2 WHERE stay_date = ?", arrival.plusDays(2));
        assertThatThrownBy(() -> hold("second", 3)).isInstanceOf(QuoteRejected.class).hasMessageContaining("free rooms");
        assertThat(shard.queryForList("SELECT quote_id FROM booking_quote WHERE hold_status = 'HELD'", UUID.class))
                .containsExactly(first.quoteId());
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(2, 2, 2);
        assertThat(shard.queryForObject("SELECT count(*) FROM quote_hold_night", Integer.class)).isEqualTo(3);
    }

    @Test
    void parallelRequestsForTheSameStayLeaveOneActiveHold() throws Exception {
        // Different request ids from one customer for one stay: without the advisory lock two of them
        // insert a HELD quote at once and one fails on booking_quote_one_active_hold_uq.
        int requests = 8;
        var start = new CyclicBarrier(requests);
        try (var pool = Executors.newFixedThreadPool(requests)) {
            var results = new ArrayList<Future<?>>();
            for (int i = 0; i < requests; i++) {
                String id = "parallel-" + i;
                results.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return hold(id, 1);
                }));
            }
            for (var result : results) {
                result.get(10, TimeUnit.SECONDS);
            }
        }
        assertThat(shard.queryForObject("SELECT count(*) FROM booking_quote WHERE hold_status = 'HELD'", Integer.class))
                .isOne();
        assertThat(shard.queryForObject("SELECT count(*) FROM booking_quote WHERE release_reason = 'REPLACED'", Integer.class))
                .isEqualTo(requests - 1);
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(1, 1, 1);
    }

    private HoldExpiry expiry(QuoteHoldWriter.Hold hold, long seconds) {
        return new HoldExpiry(DATABASES_UNDER_TEST, Clock.fixed(hold.expiresAt().plusSeconds(seconds), ZoneOffset.UTC));
    }

    @Test
    void expiryRestoresOnlyTheHeldUnitsOnceAtTheDeadline() {
        var first = hold("first", 2);
        expiry(first, -1).sweep();
        assertThat(shard.queryForObject("SELECT hold_status FROM booking_quote", String.class)).isEqualTo("HELD");
        shard.update("UPDATE room_inventory_day SET reserved_quantity = 1");
        var job = expiry(first, 0);
        job.sweep();
        job.sweep();
        assertThat(shard.queryForObject("SELECT hold_status FROM booking_quote", String.class)).isEqualTo("EXPIRED");
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(0, 0, 0);
        assertThat(shard.queryForList("SELECT reserved_quantity FROM room_inventory_day", Integer.class))
                .containsExactly(1, 1, 1);
    }

    @Test
    void latePaymentExpiresImmediatelyBeforeTheNextSweep() {
        var first = hold("late", 1);
        var job = expiry(first, 1);
        var tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
        for (int i = 0; i < 2; i++) {
            var result = tx.execute(status -> job.lockForPayment(shard, first.quoteId()));
            assertThat(result).isEqualTo(HoldExpiry.Decision.QUOTE_EXPIRED);
        }
        assertThat(shard.queryForObject("SELECT sum(held_quantity) FROM room_inventory_day", Integer.class)).isZero();
    }

    @Test
    void sweepSkipsAConversionInProgressAndLeavesTheConvertedQuoteAlone() {
        var first = hold("paid", 1);
        var tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
        var job = expiry(first, 1);
        tx.executeWithoutResult(status -> {
            assertThat(expiry(first, -1).lockForPayment(shard, first.quoteId())).isEqualTo(HoldExpiry.Decision.HELD);
            java.util.concurrent.CompletableFuture.runAsync(job::sweep).orTimeout(5, TimeUnit.SECONDS).join();
            shard.update("UPDATE booking_quote SET hold_status = 'CONVERTED'");
            shard.update("UPDATE room_inventory_day SET held_quantity = 0, reserved_quantity = 1");
        });
        job.sweep();
        assertThat(shard.queryForObject("SELECT hold_status FROM booking_quote", String.class)).isEqualTo("CONVERTED");
        assertThat(shard.queryForObject("SELECT sum(reserved_quantity) FROM room_inventory_day", Integer.class)).isEqualTo(3);
    }

    @Test
    void lockedFirstPageDoesNotStarveLaterHolds() {
        var last = hold("last", 1);
        shard.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, total_amount, currency, hold_status, created_at, expires_at)
                SELECT gen_random_uuid(), platform_code, 'early-' || n, request_hash, 'other-' || n,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, total_amount, currency, hold_status, created_at, expires_at - interval '1 minute'
                FROM booking_quote CROSS JOIN generate_series(1,100) AS n
                """);
        var job = expiry(last, 0);
        var tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
        tx.executeWithoutResult(status -> {
            shard.queryForList("SELECT quote_id FROM booking_quote WHERE quote_id <> ? FOR UPDATE", last.quoteId());
            java.util.concurrent.CompletableFuture.runAsync(job::sweep).orTimeout(10, TimeUnit.SECONDS).join();
            assertThat(shard.queryForObject("SELECT hold_status FROM booking_quote WHERE quote_id = ?",
                    String.class, last.quoteId())).isEqualTo("EXPIRED");
        });
    }
}
