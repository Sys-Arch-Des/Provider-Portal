package com.roomscanner.pp.account;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes sessions and failed sign-ins that nothing needs any more. A session ends at its refresh deadline at the
 * latest, also after a logout, and a failed sign-in counts for one minute. Both are kept for 30 more days, to look
 * into a problem.
 */
@Component
final class SessionCleanup {
    static final Duration KEPT_FOR = Duration.ofDays(30);
    /** Small enough for the database's answer limit of 3 seconds, also on the first run. */
    static final int BATCH = 1_000;

    private static final Logger log = LoggerFactory.getLogger(SessionCleanup.class);

    private final AccountShardDataSources shards;
    private final Clock clock;

    SessionCleanup(AccountShardDataSources shards, Clock clock) {
        this.shards = shards;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 600_000)
    void deleteOldRows() {
        var before = Timestamp.from(clock.instant().minus(KEPT_FOR));
        shards.byDestination().forEach((name, source) -> {
            var shard = new JdbcTemplate(source);
            try {
                // Another copy of the service may delete at the same time, so each skips the rows the other holds.
                deleteInBatches(shard, """
                        DELETE FROM app_session WHERE session_id IN (
                            SELECT session_id FROM app_session WHERE refresh_expires_at < ? LIMIT ? FOR UPDATE SKIP LOCKED)
                        """, before);
                deleteInBatches(shard, """
                        DELETE FROM failed_login WHERE failure_id IN (
                            SELECT failure_id FROM failed_login WHERE failed_at < ? LIMIT ? FOR UPDATE SKIP LOCKED)
                        """, before);
            } catch (DataAccessException e) {
                log.warn("Old sessions on {} could not be deleted: {}", name, e.getClass().getSimpleName());
            }
        });
    }

    private static void deleteInBatches(JdbcTemplate shard, String sql, Timestamp before) {
        int deleted;
        do {
            deleted = shard.update(sql, before, BATCH);
        } while (deleted == BATCH);
    }
}
