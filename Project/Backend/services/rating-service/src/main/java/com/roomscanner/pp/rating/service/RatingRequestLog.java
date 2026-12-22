package com.roomscanner.pp.rating.service;

import com.roomscanner.pp.rating.domain.RatingRequest;
import com.roomscanner.pp.rating.domain.RatingScope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * One row in {@code rating_request} for every request PP sends CP (M2-38c): written as {@code PENDING} before the
 * request goes out, then {@code SUCCEEDED} or {@code FAILED} with the number of attempts pp-messaging published (D1).
 *
 * <p>The log is for tracing only. Writing it never decides the answer: if the database refuses a row, the request
 * still goes to CP and the provider still gets CP's answer.
 */
@Component
class RatingRequestLog {

    private static final Logger log = LoggerFactory.getLogger(RatingRequestLog.class);
    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final String platformId;
    private final Duration replyTimeout;

    RatingRequestLog(JdbcTemplate jdbc, Clock clock, @Value("${rating.cp.platform-id}") String platformId,
                     @Value("${pp.messaging.retry.reply-timeout:5s}") Duration replyTimeout) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.platformId = platformId;
        this.replyTimeout = replyTimeout;
    }

    /** Records a new request and returns its correlationId, the key pp-messaging uses on every attempt. */
    UUID start(UUID providerId, RatingScope scope) {
        UUID correlationId = UUID.randomUUID();
        Instant now = clock.instant();
        write("start", () -> jdbc.update("""
                INSERT INTO rating_request (correlation_id, provider_id, provider_platform, scope, status, attempt,
                                            next_retry_at, sent_at)
                VALUES (?, ?, ?, ?, 'PENDING', 1, ?, ?)
                """, correlationId, providerId, platformId, scope.name(),
                Timestamp.from(now.plus(replyTimeout)), Timestamp.from(now)));
        return correlationId;
    }

    /** CP replied with data. */
    void succeeded(UUID correlationId, int attempts) {
        write("succeeded", () -> jdbc.update("""
                UPDATE rating_request SET status = 'SUCCEEDED', attempt = ?, replied_at = ?, next_retry_at = NULL
                WHERE correlation_id = ?
                """, clamp(attempts), Timestamp.from(clock.instant()), correlationId));
    }

    /** CP replied with an error, or there was no usable reply ({@code replied} false). */
    void failed(UUID correlationId, int attempts, boolean replied, String error) {
        String trimmed = error == null ? null
                : error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        write("failed", () -> jdbc.update("""
                UPDATE rating_request SET status = 'FAILED', attempt = ?, replied_at = ?, next_retry_at = NULL,
                                          last_error = ?
                WHERE correlation_id = ?
                """, clamp(attempts), replied ? Timestamp.from(clock.instant()) : null, trimmed, correlationId));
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
