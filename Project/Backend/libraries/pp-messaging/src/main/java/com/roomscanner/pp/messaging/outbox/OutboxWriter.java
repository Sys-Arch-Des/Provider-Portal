package com.roomscanner.pp.messaging.outbox;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Writes an event to the {@code outbox_event} table of one database, in the caller's transaction, so the event
 * exists if and only if the business change committed. {@link OutboxRelay} publishes it to Kafka afterwards.
 *
 * <p>One writer per database: a sharded service builds one for each shard and uses the shard's own writer inside
 * that shard's transaction. A call outside a transaction on that database fails, because the event would then be
 * written even if the change is rolled back.
 */
public final class OutboxWriter {

    private static final String INSERT = """
            INSERT INTO outbox_event (event_id, aggregate_id, topic, event_type, payload)
            VALUES (?, ?, ?, ?, ?::jsonb)
            """;

    private final JdbcTemplate jdbc;
    private final EnvelopeCodec codec;

    public OutboxWriter(JdbcTemplate jdbc, EnvelopeCodec codec) {
        this.jdbc = jdbc;
        this.codec = codec;
    }

    /**
     * Queues {@code envelope} for {@code topic}.
     *
     * @param key the Kafka record key: the business ID (a branch, a room, a booking), or null for none. Events with
     *            the same key are published in the order they were written.
     * @throws IllegalStateException if no transaction on this database is active, or the messageId is not a UUID
     */
    public void enqueue(String topic, String key, MessageEnvelope<?> envelope) {
        requireTransaction();
        jdbc.update(INSERT, eventId(envelope), key, topic, envelope.type(), codec.encode(envelope));
    }

    /** Builds an event (it carries a correlationId, deviation D-1), queues it and returns it. */
    public <T> MessageEnvelope<T> enqueueEvent(String topic, String key, String type, T payload) {
        MessageEnvelope<T> event = MessageEnvelope.event(type, payload);
        enqueue(topic, key, event);
        return event;
    }

    private void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.hasResource(jdbc.getDataSource())) {
            throw new IllegalStateException(
                    "An outbox event must be written in the transaction of the change it reports, on the same database");
        }
    }

    private static UUID eventId(MessageEnvelope<?> envelope) {
        try {
            return UUID.fromString(envelope.messageId());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("The outbox needs a UUID messageId, got " + envelope.messageId(), e);
        }
    }
}
