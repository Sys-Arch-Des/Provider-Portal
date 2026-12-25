package com.roomscanner.pp.account;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import com.roomscanner.pp.account.LoginRouteResolver.Route;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Pauses password sign-in for an account after five wrong passwords within 60 seconds. Every decision holds the
 * account row lock, so concurrent attempts through either identifier are counted one after another.
 */
@Component
final class PasswordLockout {
    static final int MAX_FAILURES = 5;
    static final Duration FAILURE_WINDOW = Duration.ofSeconds(60);
    static final Duration BLOCK_DURATION = Duration.ofMinutes(5);

    private final AccountShardTransactions shards;
    private final Clock clock;

    PasswordLockout(AccountShardTransactions shards, Clock clock) {
        this.shards = shards;
        this.clock = clock;
    }

    /** Counts a wrong password. Attempts during a block are ignored, so they cannot extend it. */
    void recordFailure(Route route) {
        unlessBlocked(route, shard -> {
            UUID account = route.accountId();
            Instant now = clock.instant();
            shard.update("DELETE FROM failed_login WHERE account_id = ? AND failed_at < ?",
                    account, Timestamp.from(now.minus(FAILURE_WINDOW)));
            shard.update("INSERT INTO failed_login (failure_id, account_id, failed_at) VALUES (?, ?, ?)",
                    UUID.randomUUID(), account, Timestamp.from(now));
            int failures = shard.queryForObject("SELECT count(*) FROM failed_login WHERE account_id = ?",
                    Integer.class, account);
            if (failures >= MAX_FAILURES) {
                shard.update("UPDATE provider_account SET blocked_until = ? WHERE account_id = ?",
                        Timestamp.from(now.plus(BLOCK_DURATION)), account);
            }
            return failures;
        });
    }

    /** Runs the work in the transaction that checked the block. Empty when blocked or no longer served here. */
    <T> Optional<T> unlessBlocked(Route route, Function<JdbcTemplate, T> work) {
        return shards.on(route.destinationRef(), shard -> lockUnblocked(shard, route.accountId())
                ? Optional.of(work.apply(shard)) : Optional.empty());
    }

    private boolean lockUnblocked(JdbcTemplate shard, UUID account) {
        return shard.query("""
                SELECT account.blocked_until
                  FROM provider_account account
                  JOIN shard_account_guard guard USING (account_id)
                 WHERE account.account_id = ? AND guard.mode = 'SERVING'
                   AND account.auth_method = 'LOCAL' AND account.account_status = 'ACTIVE'
                   FOR UPDATE OF account FOR SHARE OF guard
                """, (rs, row) -> {
                    Timestamp blockedUntil = rs.getTimestamp("blocked_until");
                    // Read the clock after the lock is held, so waiting attempts are judged at their own turn.
                    return blockedUntil == null || !clock.instant().isBefore(blockedUntil.toInstant());
                }, account).stream().findFirst().orElse(false);
    }
}
