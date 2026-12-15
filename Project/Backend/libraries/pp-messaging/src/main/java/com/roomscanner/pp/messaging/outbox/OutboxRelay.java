package com.roomscanner.pp.messaging.outbox;

import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
 * {@code attempt}.
 *
 * <p>A run holds its transaction, and so the lock, while it talks to the broker. {@code sendTimeout} bounds the whole
 * run, including the time a send call itself blocks (the producer's {@code max.block.ms}): no new send starts once it
 * has passed, rows not started are left untouched for the next run, and after a topic's first send fails at once
 * (missing topic, broker down) its other rows are skipped for this run instead of each blocking in turn. A run can
 * overrun {@code sendTimeout} by at most one send's blocking time, so keep that below it.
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
            RETURNING publish_attempts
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

    /**
     * Publishes what is due. Returns the number of rows the broker acknowledged, so a caller can run again while it
     * is above 0; failed or skipped rows do not count, so a broker outage ends the loop instead of spinning.
     */
    public int publishPending() {
        Integer sent = transaction.execute(status -> {
            if (!Boolean.TRUE.equals(jdbc.queryForObject(LOCK, Boolean.class))) {
                return 0; // another instance is publishing this database
            }
            List<Row> rows = jdbc.query(CLAIM, (rs, rowNum) ->
                    new Row(rs.getLong("seq"), rs.getString("topic"), rs.getString("aggregate_id"), rs.getString("payload")),
                    batchSize);
            return rows.isEmpty() ? 0 : send(rows);
        });
        return sent == null ? 0 : sent;
    }

    private int send(List<Row> rows) {
        long deadline = System.nanoTime() + sendTimeout.toNanos();
        int published = 0;
        for (Send send : startSends(rows, deadline)) {
            if (Thread.currentThread().isInterrupted()) {
                break; // shutting down: the rest stay as they are and, at least once, go out on the next run
            }
            if (settle(send.row(), send.ack(), deadline)) {
                published++;
            }
        }
        return published;
    }

    /** Starts a send per row until the deadline; rows not started are left untouched for the next run. */
    private List<Send> startSends(List<Row> rows, long deadline) {
        List<Send> started = new ArrayList<>(rows.size());
        Set<String> failedTopics = new HashSet<>();
        for (Row row : rows) {
            if (System.nanoTime() >= deadline) {
                log.warn("Outbox run hit the send timeout of {}; {} of {} rows left for the next run",
                        sendTimeout, rows.size() - started.size(), rows.size());
                break;
            }
            if (failedTopics.contains(row.topic())) {
                continue; // this topic just failed; its other rows wait for the next run, with no attempt counted
            }
            CompletableFuture<Void> ack = start(row);
            if (ack.isCompletedExceptionally()) {
                failedTopics.add(row.topic());
            }
            started.add(new Send(row, ack));
        }
        return started;
    }

    private CompletableFuture<Void> start(Row row) {
        try {
            return sender.send(row.topic(), row.key(), row.payload());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** @return true if the broker acknowledged the row and it is marked published */
    private boolean settle(Row row, CompletableFuture<Void> ack, long deadline) {
        try {
            ack.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            jdbc.update(MARK_PUBLISHED, row.seq());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // not a broker failure: no attempt is counted
        } catch (ExecutionException e) {
            markFailed(row, e.getCause() == null ? e : e.getCause());
        } catch (TimeoutException e) {
            markFailed(row, new TimeoutException("no acknowledgement from Kafka within " + sendTimeout));
        }
        return false;
    }

    private void markFailed(Row row, Throwable cause) {
        Integer attempts = jdbc.queryForObject(MARK_FAILED, Integer.class, cause.toString(), row.seq());
        if (attempts != null && attempts >= ERROR_AFTER_ATTEMPTS) {
            log.error("Outbox event {} on {} failed {} times: {}", row.seq(), row.topic(), attempts, cause.toString());
        } else {
            log.warn("Outbox event {} on {} not published (attempt {}): {}", row.seq(), row.topic(), attempts, cause.toString());
        }
    }

    private record Row(long seq, String topic, String key, String payload) {
    }

    /** A row whose send has started, with the broker's acknowledgement to wait for. */
    private record Send(Row row, CompletableFuture<Void> ack) {
    }
}
