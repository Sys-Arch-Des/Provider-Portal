package com.roomscanner.pp.messaging.inbox;

import com.roomscanner.pp.messaging.MessageEnvelope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Drops a message that a consumer has already handled (contract §8.4: duplicates are skipped by {@code messageId}).
 * The claim and the handler run in one transaction on the consumer's database, so a handler that fails leaves no
 * claim behind and the redelivered message runs again. Business-level idempotency (same order, new messageId)
 * stays the handler's job.
 */
public final class InboxDeduplicator {

    private static final String CLAIM = """
            INSERT INTO inbox_message (consumer, message_id, message_type) VALUES (?, ?, ?)
            ON CONFLICT (consumer, message_id) DO NOTHING
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public InboxDeduplicator(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /**
     * Runs {@code handler} unless {@code consumer} already handled this message. Joins the caller's transaction
     * if there is one.
     *
     * @return true if the handler ran, false if the message was a duplicate
     */
    public boolean processOnce(String consumer, MessageEnvelope<?> envelope, Runnable handler) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            if (jdbc.update(CLAIM, consumer, envelope.messageId(), envelope.type()) == 0) {
                return false;
            }
            handler.run();
            return true;
        }));
    }
}
