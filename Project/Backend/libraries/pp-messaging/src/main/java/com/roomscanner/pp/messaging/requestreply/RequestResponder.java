package com.roomscanner.pp.messaging.requestreply;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The answering side of request/reply (contract §1.3, §8.2): finds the handler for a request's type and publishes the
 * reply on the operation's reply topic, so the asking side can match it by correlationId and reply type.
 *
 * <p>The reply copies the request's correlationId, attempt and record key. A handler returns a {@link Reply} (data or
 * error); an exception it throws becomes a retryable {@code TEMPORARILY_UNAVAILABLE} reply, never a silent drop.
 * A request that cannot be decoded, or whose type has no handler here, is logged and gets no reply: the contract
 * allows {@code UNSUPPORTED_MESSAGE_TYPE} only "when a reply can be routed", and the reply type needed to route it
 * is unknown. The asker then ends as UNKNOWN and reconciles.
 *
 * <p>Transport-agnostic: the listener that reads the request topic calls {@link #onRecord}.
 */
public final class RequestResponder {

    private static final Logger log = LoggerFactory.getLogger(RequestResponder.class);

    /** Answers one request. The payload is the request's {@code payload} object. */
    @FunctionalInterface
    public interface Handler {
        Reply<?> handle(JsonNode payload);
    }

    /** Answers one request that must be stored or recognised: it also gets the correlationId and the other fields. */
    @FunctionalInterface
    public interface EnvelopeHandler {
        Reply<?> handle(MessageEnvelope<JsonNode> request);
    }

    private final EnvelopeSender sender;
    private final EnvelopeCodec codec;
    private final Map<String, Registered> handlers = new ConcurrentHashMap<>();

    public RequestResponder(EnvelopeSender sender, EnvelopeCodec codec) {
        this.sender = sender;
        this.codec = codec;
    }

    /** Answers {@code operation}'s requests with {@code handler}, one at a time. One handler per request type. */
    public RequestResponder on(KafkaOperation operation, Handler handler) {
        return on(operation, handler, Runnable::run);
    }

    /**
     * For a handler that waits for another system: it runs on {@code executor}, so the listener goes on with the next
     * request. Give the executor a limit; when it refuses a request, the asker gets a retryable
     * {@code TEMPORARILY_UNAVAILABLE} at once.
     *
     * <p>Requests may then run at the same time and in any order, also two attempts of one request. The listener may
     * commit a request before it is answered, so one that is lost when the service stops comes back only when the
     * asker resends it (D1).
     */
    public RequestResponder on(KafkaOperation operation, Handler handler, Executor executor) {
        return onEnvelope(operation, request -> handler.handle(request.payload()), executor);
    }

    /**
     * Like {@link #on(KafkaOperation, Handler)}, for a handler that needs the whole request. A resend has the same
     * correlationId but a new messageId, so use the correlationId to find an earlier reply.
     */
    public RequestResponder onEnvelope(KafkaOperation operation, EnvelopeHandler handler) {
        return onEnvelope(operation, handler, Runnable::run);
    }

    /** Like {@link #on(KafkaOperation, Handler, Executor)}, for a handler that needs the whole request. */
    public RequestResponder onEnvelope(KafkaOperation operation, EnvelopeHandler handler, Executor executor) {
        Registered previous = handlers.putIfAbsent(operation.requestType(), new Registered(operation, handler, executor));
        if (previous != null) {
            throw new IllegalStateException("A handler for " + operation.requestType() + " is already registered");
        }
        return this;
    }

    /** The request topics this responder has handlers for: what a listener must subscribe to. */
    public Set<String> requestTopics() {
        return handlers.values().stream().map(r -> r.operation().requestTopic())
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Handles one record read from a request topic.
     *
     * @return completes when the reply is acknowledged by the broker, or at once when there is nothing to reply
     */
    public CompletableFuture<Void> onRecord(String key, String json) {
        MessageEnvelope<JsonNode> request;
        try {
            request = codec.decode(json);
        } catch (EnvelopeCodec.InvalidEnvelopeException e) {
            log.warn("Dropped a request that is not a valid envelope: {}", e.getMessage());
            return CompletableFuture.completedFuture(null);
        }
        Registered registered = handlers.get(request.type());
        if (registered == null) {
            log.warn("Dropped a request of unsupported type {} (correlationId {})", request.type(), request.correlationId());
            return CompletableFuture.completedFuture(null);
        }
        try {
            return CompletableFuture.supplyAsync(() -> answer(registered, request), registered.executor())
                    .thenCompose(reply -> send(registered, key, request, reply));
        } catch (RejectedExecutionException e) {
            log.warn("The executor refused {} (correlationId {})", request.type(), request.correlationId());
            return send(registered, key, request, Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Too busy. Try again."));
        }
    }

    /** Never throws: the listener would redeliver the request and run the handler again. The asker resends it (D1). */
    private CompletableFuture<Void> send(Registered registered, String key, MessageEnvelope<JsonNode> request, Reply<?> reply) {
        try {
            return sender.send(registered.operation().replyTopic(), key, encodeReply(registered, request, reply));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * A reply that cannot be written (data Jackson cannot serialise) is the handler's bug. It must not escape, or the
     * listener would redeliver the request and run the handler again each time; the asker gets a retryable error instead.
     */
    private String encodeReply(Registered registered, MessageEnvelope<JsonNode> request, Reply<?> reply) {
        try {
            return codec.encode(request.reply(registered.operation().replyType(), reply));
        } catch (RuntimeException e) {
            log.error("Reply of {} could not be encoded (correlationId {})", request.type(), request.correlationId(), e);
            Reply<?> fallback = Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "The request could not be processed. Try again.");
            return codec.encode(request.reply(registered.operation().replyType(), fallback));
        }
    }

    private Reply<?> answer(Registered registered, MessageEnvelope<JsonNode> request) {
        try {
            return Objects.requireNonNull(registered.handler().handle(request), "the handler returned no reply");
        } catch (RuntimeException e) {
            log.error("Handler for {} failed (correlationId {})", request.type(), request.correlationId(), e);
            return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "The request could not be processed. Try again.");
        }
    }

    private record Registered(KafkaOperation operation, EnvelopeHandler handler, Executor executor) {
    }
}
