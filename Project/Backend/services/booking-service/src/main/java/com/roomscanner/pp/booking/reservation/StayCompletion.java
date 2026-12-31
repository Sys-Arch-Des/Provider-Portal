package com.roomscanner.pp.booking.reservation;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Completes approved bookings after the stay (contract §4.11): when the check-out day is over at the property. There is no
 * check-out hour, and on that day the guest can still be in the room. A booking that nobody approved stays pending.
 */
@Component
class StayCompletion {

    private static final Logger log = LoggerFactory.getLogger(StayCompletion.class);
    private static final int BATCH = 100;
    /** No place on earth is further ahead, so a check-out day that is not over here is not over anywhere. */
    private static final ZoneOffset FURTHEST_AHEAD = ZoneOffset.ofHours(14);

    private record Stay(UUID booking, LocalDate checkOut) {}

    private final BookingDatabases databases;
    private final BookingOutcomes outcomes;
    private final Clock clock;

    @Autowired
    StayCompletion(BookingDatabases databases, BookingOutcomes outcomes) {
        this(databases, outcomes, Clock.systemUTC());
    }

    StayCompletion(BookingDatabases databases, BookingOutcomes outcomes, Clock clock) {
        this.databases = databases;
        this.outcomes = outcomes;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${booking.completion.check:PT10M}",
            initialDelayString = "${booking.completion.check:PT10M}")
    void sweep() {
        for (ShardId id : databases.shardIds()) {
            try {
                completeEnded(id, databases.shard(id));
            } catch (RuntimeException failure) {
                log.error("Shard {} failed; its ended stays wait for the next turn", id, failure);
            }
        }
    }

    private void completeEnded(ShardId id, JdbcTemplate shard) {
        var transaction = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
        Instant now = clock.instant();
        Stay last = new Stay(new UUID(0, 0), LocalDate.EPOCH);
        List<Stay> ended;
        do {
            // Goes on after the last one, so a booking that fails is not read again before the next turn.
            ended = endedAfter(last, shard, now);
            for (Stay stay : ended) {
                try {
                    transaction.executeWithoutResult(status -> complete(id, shard, stay.booking()));
                } catch (TransactionException | DataAccessResourceFailureException | TransientDataAccessException failure) {
                    throw failure; // the database does not answer, so the others would only wait for it too
                } catch (RuntimeException failure) {
                    log.error("Failed to complete booking {}", stay.booking(), failure);
                }
                last = stay;
            }
        } while (ended.size() == BATCH);
    }

    private static List<Stay> endedAfter(Stay last, JdbcTemplate shard, Instant now) {
        return shard.query("""
                SELECT booking_id, check_out FROM booking
                WHERE status = 'APPROVED' AND check_out < ? AND check_out < (?::timestamptz AT TIME ZONE property_timezone)::date
                  AND (check_out, booking_id) > (?, ?)
                ORDER BY check_out, booking_id LIMIT ?
                """, (row, index) -> new Stay(row.getObject("booking_id", UUID.class),
                row.getObject("check_out", LocalDate.class)),
                LocalDate.ofInstant(now, FURTHEST_AHEAD), Timestamp.from(now),
                last.checkOut(), last.booking(), BATCH);
    }

    /** The status, its history and the message to CP change together or not at all. */
    private void complete(ShardId id, JdbcTemplate shard, UUID booking) {
        // No row: another instance is completing it now, or already has.
        shard.queryForList("""
                UPDATE booking SET status = 'COMPLETED', version = version + 1, updated_at = now()
                WHERE booking_id = (SELECT booking_id FROM booking WHERE booking_id = ? AND status = 'APPROVED'
                                    FOR UPDATE SKIP LOCKED)
                RETURNING version
                """, Integer.class, booking).forEach(version -> {
            shard.update("""
                    INSERT INTO booking_status_history (booking_id, version, change_kind, from_status, to_status, actor)
                    VALUES (?, ?, 'STATUS', 'APPROVED', 'COMPLETED', 'SYSTEM')
                    """, booking, version);
            outcomes.enqueue(id, booking);
        });
    }
}
