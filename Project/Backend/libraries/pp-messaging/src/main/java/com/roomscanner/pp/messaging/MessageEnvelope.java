package com.roomscanner.pp.messaging;

import java.time.Instant;
import java.util.UUID;

/**
 * Envelope of every Kafka message between PP and CP (PP API contract v0.5 §1.2).
 *
 * @param messageId     one published message; a resend gets a new ID, broker redelivery keeps it
 * @param correlationId one logical request, constant across resends; replies copy it; null for plain events
 * @param type          exact operation type, for example {@code booking.quote.request}
 * @param timestamp     when this message was published
 * @param attempt       1 for the first send, +1 per intentional resend; replies echo it; null for events
 * @param payload       request or event data; for replies a {@link Reply}
 */
public record MessageEnvelope<T>(
        String messageId,
        String correlationId,
        String type,
        Instant timestamp,
        Integer attempt,
        T payload) {

    /** First send of a new request. */
    public static <T> MessageEnvelope<T> request(String type, T payload) {
        return new MessageEnvelope<>(newId(), newId(), type, Instant.now(), 1, payload);
    }

    /** Intentional resend of this request: new message ID, same correlation ID, next attempt. */
    public MessageEnvelope<T> resend() {
        return new MessageEnvelope<>(newId(), correlationId, type, Instant.now(), attempt + 1, payload);
    }

    /** Reply to this request: copies the correlation ID and attempt. */
    public <R> MessageEnvelope<Reply<R>> reply(String replyType, Reply<R> reply) {
        return new MessageEnvelope<>(newId(), correlationId, replyType, Instant.now(), attempt, reply);
    }

    /** An event with no request/reply correlation. */
    public static <T> MessageEnvelope<T> event(String type, T payload) {
        return new MessageEnvelope<>(newId(), null, type, Instant.now(), null, payload);
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }
}
