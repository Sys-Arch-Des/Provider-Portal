package com.roomscanner.pp.booking.quote;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class HoldExpiry {
    private static final Logger log = LoggerFactory.getLogger(HoldExpiry.class);
    private final BookingDatabases databases;
    private final Clock clock;

    @Autowired
    public HoldExpiry(BookingDatabases databases) {
        this(databases, Clock.systemUTC());
    }

    HoldExpiry(BookingDatabases databases, Clock clock) {
        this.databases = databases;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${booking.expiry.delay:PT10S}", initialDelayString = "${booking.expiry.delay:PT10S}")
    public void sweep() {
        for (var id : databases.shardIds()) {
            try {
                var shard = databases.shard(id);
                var tx = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
                Timestamp cutoff = Timestamp.from(clock.instant());
                // Advance past skipped and failed rows. Each new sweep revisits them.
                Candidate cursor = null;
                while (true) {
                    var due = shard.query("""
                            SELECT quote_id, expires_at FROM booking_quote
                            WHERE hold_status = 'HELD' AND expires_at <= ?
                              AND (?::uuid IS NULL OR (expires_at, quote_id) > (?, ?))
                            ORDER BY expires_at, quote_id LIMIT 100
                            """, (rs, i) -> new Candidate(rs.getObject(1, UUID.class), rs.getTimestamp(2)),
                            cutoff, cursor == null ? null : cursor.id(), cursor == null ? null : cursor.expiry(),
                            cursor == null ? null : cursor.id());
                    for (Candidate candidate : due) {
                        try {
                            tx.executeWithoutResult(status -> check(shard, candidate.id(), true));
                        } catch (RuntimeException failure) {
                            log.error("Failed to expire quote {} on shard {}", candidate.id(), id, failure);
                        }
                    }
                    if (due.size() < 100) {
                        break;
                    }
                    cursor = due.getLast();
                }
            } catch (RuntimeException failure) {
                log.error("Failed to scan shard {} for expired holds", id, failure);
            }
        }
    }

    private record Candidate(UUID id, Timestamp expiry) {}

    public enum Decision { HELD, QUOTE_EXPIRED, QUOTE_ALREADY_USED, QUOTE_NOT_FOUND }

    /** PP-04 must use the same shard DataSource and persist the decision or convert the hold in this same transaction before releasing the lock. */
    public Decision lockForPayment(JdbcTemplate shard, UUID quote) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.hasResource(shard.getDataSource())) {
            throw new IllegalStateException("Payment requires a transaction on the quote shard");
        }
        return lock(shard, quote);
    }

    /** Locks the quote for the caller's transaction and expires it when its time is over. PP-10 uses it too. */
    Decision lock(JdbcTemplate shard, UUID quote) {
        return check(shard, quote, false);
    }

    private Decision check(JdbcTemplate shard, UUID quote, boolean skipBusy) {
        String sql = """
                SELECT hold_status, expires_at, check_in, check_out FROM booking_quote
                WHERE quote_id = ? FOR UPDATE
                """ + (skipBusy ? " SKIP LOCKED" : "");
        return shard.query(sql, rows -> {
            if (!rows.next()) {
                return Decision.QUOTE_NOT_FOUND;
            }
            String state = rows.getString("hold_status");
            if ("CONVERTED".equals(state)) {
                return Decision.QUOTE_ALREADY_USED;
            }
            if (!"HELD".equals(state)) {
                return Decision.QUOTE_EXPIRED;
            }
            var now = clock.instant();
            if (now.isBefore(rows.getTimestamp("expires_at").toInstant())) {
                return Decision.HELD;
            }
            QuoteHoldWriter.releaseNights(shard, quote, rows.getObject("check_in", LocalDate.class),
                    rows.getObject("check_out", LocalDate.class));
            shard.update("""
                    UPDATE booking_quote SET hold_status = 'EXPIRED', released_at = ?, release_reason = 'EXPIRED'
                    WHERE quote_id = ?
                    """, Timestamp.from(now), quote);
            return Decision.QUOTE_EXPIRED;
        }, quote);
    }
}
