package com.roomscanner.pp.messaging.requestreply;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.RetryPolicy;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends a request and waits for the reply matching its correlationId and the operation's reply type
 * (contract §1.3, decision D1).
 *
 * <ul>
 *   <li>The first send is followed by up to {@link RetryPolicy#maxResends()} resends, one per reply timeout.</li>
 *   <li>A resend keeps correlationId, key and payload; it gets a new messageId and attempt + 1.</li>
 *   <li>The first reply to any attempt settles the request ({@link ReplyCorrelator}).</li>
 *   <li>If no attempt is answered, or the client closes first, the outcome is {@link RequestOutcome.Unknown}:
 *       the caller reconciles. Only a reply whose data does not fit the requested type fails the future.</li>
 * </ul>
 *
 * <p>Threads: one daemon timer thread only dispatches, so it never waits for the broker. Publishing, resending and
 * completing the returned future run on virtual threads. On JDK 21 a send can still pin its carrier thread while the
 * Kafka client waits for metadata (up to {@code producer-max-block}), so keep that small.
 * Replies must be fed to the same {@link ReplyCorrelator} by the reply listener.
 */
public final class RequestReplyClient implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RequestReplyClient.class);

    private final EnvelopeSender sender;
    private final ReplyCorrelator correlator;
    private final EnvelopeCodec codec;
    private final RetryPolicy policy;
    private final CompletableFuture<Void> ready;
    private final Duration readyTimeout;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "pp-messaging-reply-timer");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentMap<String, InFlight> inFlight = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public RequestReplyClient(EnvelopeSender sender, ReplyCorrelator correlator, EnvelopeCodec codec,
                              RetryPolicy policy) {
        this(sender, correlator, codec, policy, CompletableFuture.completedFuture(null), Duration.ZERO);
    }

    /**
     * @param ready        completes when the reply listener will read replies published from now on. A request made
     *                     before that waits (up to {@code readyTimeout}), so its reply cannot be missed.
     * @param readyTimeout after this long the first send goes out anyway, and the normal resends still apply
     */
    public RequestReplyClient(EnvelopeSender sender, ReplyCorrelator correlator, EnvelopeCodec codec,
                              RetryPolicy policy, CompletableFuture<Void> ready, Duration readyTimeout) {
        this.sender = sender;
        this.correlator = correlator;
        this.codec = codec;
        this.policy = policy;
        this.ready = ready;
        this.readyTimeout = readyTimeout;
    }

    /** Untyped request: the reply's {@code data} stays a JSON tree. */
    public CompletableFuture<RequestOutcome<JsonNode>> request(KafkaOperation operation, String key, Object payload) {
        return request(operation, key, payload, JsonNode.class);
    }

    /** Untyped request under a known correlationId. */
    public CompletableFuture<RequestOutcome<JsonNode>> request(KafkaOperation operation, String key, Object payload,
                                                               String correlationId) {
        return request(operation, key, payload, JsonNode.class, correlationId);
    }

    /**
     * Starts a new logical request with a fresh correlationId.
     *
     * @param key           Kafka record key: the business ID, so every attempt lands on the same partition
     * @param replyDataType type of the reply's {@code data} object
     */
    public <T> CompletableFuture<RequestOutcome<T>> request(KafkaOperation operation, String key, Object payload,
                                                            Class<T> replyDataType) {
        return request(operation, key, payload, replyDataType, UUID.randomUUID().toString());
    }

    /**
     * Starts or resumes a logical request under a known correlationId. If the reply's {@code data} cannot be
     * converted to {@code replyDataType}, the returned future completes exceptionally (as in CP); the request
     * is settled and is not resent.
     *
     * @throws IllegalStateException if the client is closed or the correlationId is already outstanding
     */
    public <T> CompletableFuture<RequestOutcome<T>> request(KafkaOperation operation, String key, Object payload,
                                                            Class<T> replyDataType, String correlationId) {
        Objects.requireNonNull(replyDataType, "replyDataType");
        return typed(register(operation, key, payload, correlationId, policy), replyDataType);
    }

    /**
     * Starts a new logical request with its own policy instead of the service's, for a call that must fit a time
     * budget (D24: CP-04 gets one 2 s attempt inside PP-08). The policy does not cover the wait for the reply
     * listener before the first send, so a caller with a hard limit also bounds its wait on the future.
     */
    public <T> CompletableFuture<RequestOutcome<T>> request(KafkaOperation operation, String key, Object payload,
                                                            Class<T> replyDataType, RetryPolicy requestPolicy) {
        Objects.requireNonNull(replyDataType, "replyDataType");
        Objects.requireNonNull(requestPolicy, "requestPolicy");
        return typed(register(operation, key, payload, UUID.randomUUID().toString(), requestPolicy), replyDataType);
    }

    private CompletableFuture<RequestOutcome<JsonNode>> register(KafkaOperation operation, String key, Object payload,
                                                             String correlationId, RetryPolicy requestPolicy) {
        requireOpen(operation);
        MessageEnvelope<Object> first = MessageEnvelope.request(operation.requestType(), correlationId, payload);
        codec.encode(first); // a payload that cannot be serialised is the caller's bug: fail before registering
        InFlight request = new InFlight(operation, key, requestPolicy);
        CompletableFuture<RequestOutcome<JsonNode>> outcome =
                correlator.register(correlationId, operation.replyType(), request.attemptsSent::get);
        inFlight.put(correlationId, request);
        outcome.whenComplete((result, failure) -> forget(correlationId, request));
        if (closed) { // close() may have drained the correlator just before our register
            correlator.expire(correlationId);
            return outcome;
        }
        transmitWhenReady(request, first);
        return outcome;
    }

    /** Holds the first send until the reply listener is positioned (or {@code readyTimeout} passes). */
    private void transmitWhenReady(InFlight request, MessageEnvelope<Object> first) {
        if (ready.isDone()) {
            transmit(request, first);
            return;
        }
        String correlationId = first.correlationId();
        // copy(): orTimeout must not complete the listener's own future
        ready.copy().orTimeout(readyTimeout.toMillis(), TimeUnit.MILLISECONDS).whenComplete((done, failure) -> {
            if (failure != null) {
                log.warn("Reply listener not ready after {}; sending {} anyway (correlationId {})",
                        readyTimeout, request.operation.id(), correlationId);
            }
            if (inFlight.containsKey(correlationId)) { // not settled or closed while waiting
                transmit(request, first);
            }
        });
    }

    private <T> CompletableFuture<RequestOutcome<T>> typed(CompletableFuture<RequestOutcome<JsonNode>> untyped,
                                                           Class<T> dataType) {
        CompletableFuture<RequestOutcome<T>> typed = new CompletableFuture<>();
        untyped.whenComplete((outcome, failure) -> {
            try {
                if (failure != null) {
                    typed.completeExceptionally(failure);
                } else {
                    typed.complete(withData(outcome, dataType));
                }
            } catch (RuntimeException e) {
                typed.completeExceptionally(e);
            }
        });
        return typed;
    }

    private <T> RequestOutcome<T> withData(RequestOutcome<JsonNode> outcome, Class<T> dataType) {
        return switch (outcome) {
            case RequestOutcome.Success<JsonNode> s -> new RequestOutcome.Success<>(
                    s.correlationId(), s.attemptsSent(), s.repliedAttempt(), dataOf(s.data(), dataType));
            case RequestOutcome.ErrorReply<JsonNode> e -> new RequestOutcome.ErrorReply<>(
                    e.correlationId(), e.attemptsSent(), e.repliedAttempt(), e.error());
            case RequestOutcome.Unknown<JsonNode> u -> new RequestOutcome.Unknown<>(u.correlationId(), u.attemptsSent());
        };
    }

    private <T> T dataOf(JsonNode data, Class<T> dataType) {
        return data == null || data.isNull() ? null : codec.convert(data, dataType);
    }

    /** Stops the timer and settles every request still waiting as UNKNOWN, so no caller blocks forever. */
    @Override
    public void close() {
        closed = true;
        timer.shutdownNow();
        inFlight.keySet().forEach(correlator::expire);
        correlator.cancelAll();
        workers.shutdown();
    }

    private void requireOpen(KafkaOperation operation) {
        if (closed) {
            throw new IllegalStateException("RequestReplyClient is closed; " + operation.id() + " not sent");
        }
    }

    private void transmit(InFlight request, MessageEnvelope<Object> envelope) {
        request.attemptsSent.set(envelope.attempt());
        try {
            workers.execute(() -> publish(request.operation, request.key, envelope));
            request.timeout = timer.schedule(() -> dispatchTimeout(request, envelope),
                    request.policy.replyTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            return; // closing: close() settles the request as UNKNOWN
        }
        if (!inFlight.containsKey(envelope.correlationId())) {
            request.timeout.cancel(false); // a reply settled the request while the timer was being set
        }
    }

    /** A failed publish is treated like a lost message: the reply timeout still drives resend or UNKNOWN. */
    private void publish(KafkaOperation operation, String key, MessageEnvelope<Object> envelope) {
        try {
            sender.send(operation.requestTopic(), key, codec.encode(envelope)).whenComplete((ignored, failure) -> {
                if (failure != null) {
                    logNotSent(operation, envelope, failure);
                }
            });
        } catch (RuntimeException e) {
            logNotSent(operation, envelope, e);
        }
    }

    private void dispatchTimeout(InFlight request, MessageEnvelope<Object> envelope) {
        try {
            workers.execute(() -> onTimeout(request, envelope));
        } catch (RejectedExecutionException e) {
            // closing: close() settles the request as UNKNOWN
        }
    }

    private void onTimeout(InFlight request, MessageEnvelope<Object> envelope) {
        if (!inFlight.containsKey(envelope.correlationId())) {
            return;
        }
        if (request.policy.canResend(envelope.attempt())) {
            log.info("{} attempt {} timed out; resending (correlationId {})",
                    request.operation.id(), envelope.attempt(), envelope.correlationId());
            transmit(request, envelope.resend());
            return;
        }
        if (correlator.expire(envelope.correlationId())) {
            log.warn("{} got no reply after {} attempts; outcome UNKNOWN, reconcile (correlationId {})",
                    request.operation.id(), envelope.attempt(), envelope.correlationId());
        }
    }

    private void forget(String correlationId, InFlight request) {
        inFlight.remove(correlationId, request);
        ScheduledFuture<?> pendingTimeout = request.timeout;
        if (pendingTimeout != null) {
            pendingTimeout.cancel(false);
        }
    }

    private static void logNotSent(KafkaOperation operation, MessageEnvelope<Object> envelope, Throwable failure) {
        log.warn("{} attempt {} (correlationId {}) was not sent: {}",
                operation.id(), envelope.attempt(), envelope.correlationId(), failure.toString());
    }

    /** State of one logical request across its attempts. */
    private static final class InFlight {
        final KafkaOperation operation;
        final String key;
        final RetryPolicy policy;
        final AtomicInteger attemptsSent = new AtomicInteger();
        volatile ScheduledFuture<?> timeout;

        InFlight(KafkaOperation operation, String key, RetryPolicy policy) {
            this.operation = operation;
            this.key = key;
            this.policy = policy;
        }
    }
}
