package com.roomscanner.pp.rating.service;

import com.roomscanner.pp.rating.domain.RatingRequest;
import com.roomscanner.pp.rating.domain.RatingScope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * One row in {@code rating_request} for every request PP sends CP (M2-38c): {@code PENDING} when it goes out, then
 * {@code SUCCEEDED} or {@code FAILED} with the number of attempts pp-messaging published (D1). Rows older than
 * {@code rating.request-log.retention} (7 days) are deleted once an hour.
 *
 * <p>The log is for tracing only. Every write runs on the rating workers, never on the caller's or the reply
 * listener's thread, and a write the database refuses is only logged: the request still goes to CP and the provider
 * still gets CP's answer.
 */
@Component
class RatingRequestLog {

    private static final Logger log = LoggerFactory.getLogger(RatingRequestLog.class);
    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ExecutorService workers;
    private final String platformId;
    private final Duration replyTimeout;
    private final Duration retention;

    RatingRequestLog(JdbcTemplate jdbc, Clock clock, @Qualifier("ratingWorkers") ExecutorService workers,
                     @Value("${rating.cp.platform-id}") String platformId,
                     @Value("${pp.messaging.retry.reply-timeout:5s}") Duration replyTimeout,
                     @Value("${rating.request-log.retention:7d}") Duration retention) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.workers = workers;
        this.platformId = platformId;
        this.replyTimeout = replyTimeout;
        this.retention = retention;
    }

    /** A request on its way to CP: its correlationId, and the write of its PENDING row. */
    record Entry(UUID correlationId, CompletableFuture<Void> written) {
    }

    /** Starts writing the PENDING row and returns at once with the correlationId to send. */
    Entry start(UUID providerId, RatingScope scope) {
        UUID correlationId = UUID.randomUUID();
        Instant now = clock.instant();
        CompletableFuture<Void> written = CompletableFuture.runAsync(() -> write("start", () -> jdbc.update("""
                INSERT INTO rating_request (correlation_id, provider_id, provider_platform, scope, status, attempt,
                                            next_retry_at, sent_at)
                VALUES (?, ?, ?, ?, 'PENDING', 1, ?, ?)
                """, correlationId, providerId, platformId, scope.name(),
                Timestamp.from(now.plus(replyTimeout)), Timestamp.from(now))), workers);
        return new Entry(correlationId, written);
    }

    /** CP replied with data. Written after the PENDING row, off the caller's thread. */
    CompletableFuture<Void> succeeded(Entry entry, int attempts) {
        Instant now = clock.instant();
        return entry.written().thenRunAsync(() -> write("succeeded", () -> jdbc.update("""
                UPDATE rating_request SET status = 'SUCCEEDED', attempt = ?, replied_at = ?, next_retry_at = NULL
                WHERE correlation_id = ?
                """, clamp(attempts), Timestamp.from(now), entry.correlationId())), workers);
    }

    /** CP replied with an error ({@code replied} true), or there was no usable reply. */
    CompletableFuture<Void> failed(Entry entry, int attempts, boolean replied, String error) {
        Instant now = clock.instant();
        String trimmed = error == null ? null
                : error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        return entry.written().thenRunAsync(() -> write("failed", () -> jdbc.update("""
                UPDATE rating_request SET status = 'FAILED', attempt = ?, replied_at = ?, next_retry_at = NULL,
                                          last_error = ?
                WHERE correlation_id = ?
                """, clamp(attempts), replied ? Timestamp.from(now) : null, trimmed, entry.correlationId())), workers);
    }

    /** Keeps the log small: one row per cache miss and per review page adds up. */
    @Scheduled(fixedDelayString = "${rating.request-log.cleanup-interval:PT1H}", initialDelayString = "PT1M")
    void deleteOldRows() {
        write("cleanup", () -> jdbc.update("DELETE FROM rating_request WHERE sent_at < ?",
                Timestamp.from(clock.instant().minus(retention))));
    }

    /** The table allows attempts 1 to 4 (D1); a different retry setting must not lose the row. */
    private static int clamp(int attempts) {
        return Math.max(1, Math.min(RatingRequest.MAX_ATTEMPTS, attempts));
    }

    private static void write(String step, Runnable update) {
        try {
            update.run();
        } catch (DataAccessException e) {
            // Class name only: a database message can carry the row's values.
            log.warn("Could not log rating request ({}): {}", step, e.getClass().getSimpleName());
        }
    }
}
