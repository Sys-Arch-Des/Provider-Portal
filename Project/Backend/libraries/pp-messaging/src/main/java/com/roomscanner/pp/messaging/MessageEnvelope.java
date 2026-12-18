package com.roomscanner.pp.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

/**
 * Envelope of every Kafka message between PP and CP (PP API contract v0.6 §1.2); same wire shape as CP's.
 *
 * @param messageId     one published message; a resend gets a new ID, broker redelivery keeps it
 * @param correlationId one logical request, constant across resends; replies copy it; events carry one too (see {@link #event})
 * @param type          exact operation type, for example {@code booking.quote.request}
 * @param timestamp     when this message was published
 * @param attempt       1 for the first send, +1 per intentional resend; replies echo it; null for events
 * @param payload       request or event data; for replies a {@link Reply}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MessageEnvelope<T>(
        String messageId,
        String correlationId,
        String type,
        Instant timestamp,
        Integer attempt,
        T payload) {

    /** First send of a new request. */
    public static <T> MessageEnvelope<T> request(String type, T payload) {
        return request(type, newId(), payload);
    }

    /** First send of a request under a known correlation ID, for example when resuming after a restart. */
    public static <T> MessageEnvelope<T> request(String type, String correlationId, T payload) {
        return new MessageEnvelope<>(newId(), correlationId, type, Instant.now(), 1, payload);
    }

    /** Intentional resend of this request: new message ID, same correlation ID, next attempt. */
    public MessageEnvelope<T> resend() {
        return new MessageEnvelope<>(newId(), correlationId, type, Instant.now(), attemptOrFirst() + 1, payload);
    }

    /** Reply to this request: copies the correlation ID and attempt. */
    public <R> MessageEnvelope<Reply<R>> reply(String replyType, Reply<R> reply) {
        return new MessageEnvelope<>(newId(), correlationId, replyType, Instant.now(), attempt, reply);
    }

    /**
     * A one-way event. Deviation D-1 from contract §1.2: events always carry a correlation ID, because CP's
     * decoder rejects an envelope without one. The ID links the event to the command it reports on.
     */
    public static <T> MessageEnvelope<T> event(String type, String correlationId, T payload) {
        return new MessageEnvelope<>(newId(), correlationId, type, Instant.now(), null, payload);
    }

    /** An event that reports on no earlier request: gets a fresh correlation ID (see D-1 above). */
    public static <T> MessageEnvelope<T> event(String type, T payload) {
        return event(type, newId(), payload);
    }

    private int attemptOrFirst() {
        return attempt == null ? 1 : attempt;
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }
}
