package com.roomscanner.pp.messaging.requestreply;

import static java.lang.System.Logger.Level.DEBUG;
import static java.lang.System.Logger.Level.WARNING;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply.MessageError;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.IntSupplier;

/**
 * Matches replies to outstanding requests by correlationId and expected reply type (contract §1.3). The first
 * valid reply for any attempt settles the request (retry decision D1).
 *
 * <p>Whoever removes the entry from the map decides the outcome: a reply, or {@link #expire} / {@link #cancelAll}
 * (UNKNOWN). The removal is atomic, so a reply racing a timeout has exactly one winner.
 */
public final class ReplyCorrelator {

    private static final System.Logger log = System.getLogger(ReplyCorrelator.class.getName());

    private record Pending(String replyType, IntSupplier attemptsSent,
                           CompletableFuture<RequestOutcome<JsonNode>> future) {
    }

    private final ConcurrentMap<String, Pending> outstanding = new ConcurrentHashMap<>();
    private final EnvelopeCodec codec;

    public ReplyCorrelator(EnvelopeCodec codec) {
        this.codec = codec;
    }

    /** @param attemptsSent how many attempts the client has published so far, read when the request settles */
    public CompletableFuture<RequestOutcome<JsonNode>> register(String correlationId, String expectedReplyType,
                                                                IntSupplier attemptsSent) {
        Pending pending = new Pending(expectedReplyType, attemptsSent, new CompletableFuture<>());
        if (outstanding.putIfAbsent(correlationId, pending) != null) {
            throw new IllegalStateException("A request with correlationId " + correlationId + " is already outstanding");
        }
        return pending.future();
    }

    /**
     * Handles one record from a reply topic.
     *
     * @return {@code true} if the reply settled an outstanding request
     */
    public boolean onReply(String json) {
        MessageEnvelope<JsonNode> reply;
        try {
            reply = codec.decode(json);
        } catch (InvalidEnvelopeException e) {
            log.log(WARNING, "Ignoring malformed reply: {0}", e.getMessage());
            return false;
        }
        Pending waiting = outstanding.get(reply.correlationId());
        if (waiting == null) {
            log.log(DEBUG, "Ignoring reply {0} for correlationId {1}: no outstanding request here",
                    reply.messageId(), reply.correlationId());
            return false;
        }
        if (!waiting.replyType().equals(reply.type())) {
            log.log(WARNING, "Ignoring reply {0} for correlationId {1}: expected {2}, received {3}",
                    reply.messageId(), reply.correlationId(), waiting.replyType(), reply.type());
            return false;
        }
        RequestOutcome<JsonNode> outcome = outcomeOf(reply, waiting);
        if (outcome == null) {
            return false;
        }
        // A timeout or another reply may have claimed this entry while we decoded it.
        return outstanding.remove(reply.correlationId(), waiting) && waiting.future().complete(outcome);
    }

    /** Settles the request as UNKNOWN unless a reply already did. */
    public boolean expire(String correlationId) {
        Pending pending = outstanding.get(correlationId);
        return pending != null
                && outstanding.remove(correlationId, pending)
                && pending.future().complete(
                        new RequestOutcome.Unknown<>(correlationId, pending.attemptsSent().getAsInt()));
    }

    /** Settles every outstanding request as UNKNOWN, e.g. on shutdown. */
    public void cancelAll() {
        outstanding.keySet().forEach(this::expire);
    }

    public int outstandingRequests() {
        return outstanding.size();
    }

    /** Null when the payload is not a definitive answer: keep waiting, so a resend can still get a valid reply. */
    private RequestOutcome<JsonNode> outcomeOf(MessageEnvelope<JsonNode> reply, Pending waiting) {
        JsonNode payload = reply.payload();
        boolean hasData = payload.has("data");
        boolean hasError = payload.hasNonNull("error");
        if (hasData == hasError) {
            log.log(WARNING, "Ignoring reply {0} for correlationId {1}: payload must carry exactly one of data or error",
                    reply.messageId(), reply.correlationId());
            return null;
        }
        int attemptsSent = waiting.attemptsSent().getAsInt();
        int repliedAttempt = reply.attempt() == null ? attemptsSent : reply.attempt();
        if (hasData) {
            return new RequestOutcome.Success<>(reply.correlationId(), attemptsSent, repliedAttempt, payload.get("data"));
        }
        try {
            MessageError error = codec.convert(payload.get("error"), MessageError.class);
            return new RequestOutcome.ErrorReply<>(reply.correlationId(), attemptsSent, repliedAttempt, error);
        } catch (InvalidEnvelopeException e) {
            log.log(WARNING, "Ignoring reply {0} for correlationId {1}: {2}", reply.messageId(), reply.correlationId(), e.getMessage());
            return null;
        }
    }
}
