package com.roomscanner.pp.messaging.outbox;

import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes the {@code outbox_event} rows of ONE database to Kafka, after the transaction that wrote them has
 * committed. A sharded service runs one relay per shard (see {@link OutboxRelayScheduler}).
 *
 * <ul>
 *   <li><b>One relay at a time per database:</b> a transaction-scoped advisory lock, so several instances of a
 *       service never publish the same row twice at once. An instance that does not get the lock does nothing.</li>
 *   <li><b>Order per key:</b> only the oldest unpublished row of each key is sent in a run, and a row that failed
 *       holds back later rows of the <em>same</em> key until it is retried. Other keys are not affected.</li>
 *   <li><b>At least once:</b> a row is marked published only after the broker acknowledged it. A crash in between
 *       publishes it again with the same {@code messageId}; consumers skip it with the inbox.</li>
 *   <li><b>Retry:</b> a failure records the error and delays the next try by 1, 2, 4 … 256, then 300 s. Rows are
 *       never dropped; from the 10th failure the log turns to ERROR so someone looks.</li>
 * </ul>
 *
 * The envelope is sent exactly as stored, so a retry keeps the same {@code messageId}, {@code correlationId} and
 * {@code attempt}. The run holds its transaction, and so the lock, while it waits for the broker, at most
 * {@code sendTimeout}.
 */
public final class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    static final int ERROR_AFTER_ATTEMPTS = 10;

    private static final String LOCK = "SELECT pg_try_advisory_xact_lock(hashtext('pp_messaging_outbox_relay'))";

    /** The oldest unpublished row of each key (rows without a key stand alone), then those that are due. */
    private static final String CLAIM = """
            SELECT seq, topic, aggregate_id, payload::text AS payload
            FROM (
                SELECT DISTINCT ON (COALESCE(aggregate_id, 'seq:' || seq))
                       seq, topic, aggregate_id, payload, next_attempt_at
                FROM outbox_event
                WHERE published_at IS NULL
                ORDER BY COALESCE(aggregate_id, 'seq:' || seq), seq
            ) oldest_per_key
            WHERE next_attempt_at <= now()
            ORDER BY seq
            LIMIT ?
            """;

    private static final String MARK_PUBLISHED = """
            UPDATE outbox_event SET published_at = now(), publish_attempts = publish_attempts + 1, last_error = NULL
            WHERE seq = ?
            """;

    private static final String MARK_FAILED = """
            UPDATE outbox_event
            SET publish_attempts = publish_attempts + 1,
                last_error = left(?, 1000),
                next_attempt_at = now() + make_interval(secs => LEAST(300, power(2, LEAST(publish_attempts, 9))))
            WHERE seq = ?
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final EnvelopeSender sender;
    private final int batchSize;
    private final Duration sendTimeout;

    public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate transaction, EnvelopeSender sender, int batchSize,
                       Duration sendTimeout) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.sender = sender;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
    }

    /** Publishes what is due. Returns the number of rows sent, so a caller can run again while it is above 0. */
    public int publishPending() {
        Integer sent = transaction.execute(status -> {
            if (!Boolean.TRUE.equals(jdbc.queryForObject(LOCK, Boolean.class))) {
                return 0; // another instance is publishing this database
            }
            List<Row> rows = jdbc.query(CLAIM, (rs, n) ->
                    new Row(rs.getLong("seq"), rs.getString("topic"), rs.getString("aggregate_id"), rs.getString("payload")),
                    batchSize);
            return rows.isEmpty() ? 0 : send(rows);
        });
        return sent == null ? 0 : sent;
    }

    private int send(List<Row> rows) {
        List<CompletableFuture<Void>> futures = new ArrayList<>(rows.size());
        for (Row row : rows) {
            futures.add(start(row));
        }
        long deadline = System.nanoTime() + sendTimeout.toNanos();
        for (int i = 0; i < rows.size(); i++) {
            settle(rows.get(i), futures.get(i), deadline);
        }
        return rows.size();
    }

    private CompletableFuture<Void> start(Row row) {
        try {
            return sender.send(row.topic(), row.key(), row.payload());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private void settle(Row row, CompletableFuture<Void> future, long deadline) {
        try {
            future.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            jdbc.update(MARK_PUBLISHED, row.seq());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            markFailed(row, e);
        } catch (ExecutionException e) {
            markFailed(row, e.getCause() == null ? e : e.getCause());
        } catch (TimeoutException e) {
            markFailed(row, new TimeoutException("no acknowledgement from Kafka within " + sendTimeout));
        }
    }

    private void markFailed(Row row, Throwable cause) {
        jdbc.update(MARK_FAILED, cause.toString(), row.seq());
        Integer attempts = jdbc.queryForObject("SELECT publish_attempts FROM outbox_event WHERE seq = ?", Integer.class, row.seq());
        if (attempts != null && attempts >= ERROR_AFTER_ATTEMPTS) {
            log.error("Outbox event {} on {} failed {} times: {}", row.seq(), row.topic(), attempts, cause.toString());
        } else {
            log.warn("Outbox event {} on {} not published (attempt {}): {}", row.seq(), row.topic(), attempts, cause.toString());
        }
    }

    private record Row(long seq, String topic, String key, String payload) {
    }
}
