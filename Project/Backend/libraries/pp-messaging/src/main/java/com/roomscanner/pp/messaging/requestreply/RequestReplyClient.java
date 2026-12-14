package com.roomscanner.pp.messaging.requestreply;

import static java.lang.System.Logger.Level.INFO;
import static java.lang.System.Logger.Level.WARNING;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.RetryPolicy;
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

/**
 * Sends a request and waits for the reply matching its correlationId and the operation's reply type
 * (contract §1.3, decision D1).
 *
 * <ul>
 *   <li>The first send is followed by up to {@link RetryPolicy#maxResends()} resends, one per reply timeout.</li>
 *   <li>A resend keeps correlationId, key and payload; it gets a new messageId and attempt + 1.</li>
 *   <li>The first reply to any attempt settles the request ({@link ReplyCorrelator}).</li>
 *   <li>If no attempt is answered, or the client closes first, the outcome is {@link RequestOutcome.Unknown}:
 *       the caller reconciles. A request never fails with an exception after it was accepted.</li>
 * </ul>
 *
 * <p>Threads: one daemon timer thread only dispatches; publishing, resending and completing the returned
 * future run on virtual threads, so a slow broker or a blocking continuation never delays other timeouts.
 * Replies must be fed to the same {@link ReplyCorrelator} by the reply listener.
 */
public final class RequestReplyClient implements AutoCloseable {

    private static final System.Logger log = System.getLogger(RequestReplyClient.class.getName());

    private final EnvelopeSender sender;
    private final ReplyCorrelator correlator;
    private final EnvelopeCodec codec;
    private final RetryPolicy policy;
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
        this.sender = sender;
        this.correlator = correlator;
        this.codec = codec;
        this.policy = policy;
    }

    /** Starts a new logical request with a fresh correlationId. */
    public CompletableFuture<RequestOutcome> send(KafkaOperation operation, String key, Object payload) {
        return send(operation, key, payload, UUID.randomUUID().toString());
    }

    /**
     * Starts or resumes a logical request under a known correlationId.
     *
     * @param key Kafka record key: the business ID, so every attempt lands on the same partition
     * @throws IllegalStateException if the client is closed or the correlationId is already outstanding
     */
    public CompletableFuture<RequestOutcome> send(KafkaOperation operation, String key, Object payload,
                                                  String correlationId) {
        requireOpen(operation);
        MessageEnvelope<Object> first = MessageEnvelope.request(operation.requestType(), correlationId, payload);
        codec.encode(first); // a payload that cannot be serialised is the caller's bug: fail before registering
        CompletableFuture<RequestOutcome> outcome = correlator.register(correlationId, operation.replyType());
        InFlight request = new InFlight(operation, key);
        inFlight.put(correlationId, request);
        outcome.whenComplete((result, failure) -> forget(correlationId, request));
        if (closed) { // close() may have drained the correlator just before our register
            correlator.expire(correlationId, 0);
            return outcome;
        }
        transmit(request, first);
        return outcome;
    }

    /** Stops the timer and settles every request still waiting as UNKNOWN, so no caller blocks forever. */
    @Override
    public void close() {
        closed = true;
        timer.shutdownNow();
        inFlight.forEach((correlationId, request) -> correlator.expire(correlationId, request.attemptsSent.get()));
        correlator.cancelAll(0);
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
                    policy.replyTimeout().toMillis(), TimeUnit.MILLISECONDS);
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
        if (policy.canResend(envelope.attempt())) {
            log.log(INFO, "{0} attempt {1} timed out; resending (correlationId {2})",
                    request.operation.id(), envelope.attempt(), envelope.correlationId());
            transmit(request, envelope.resend());
            return;
        }
        if (correlator.expire(envelope.correlationId(), envelope.attempt())) {
            log.log(WARNING, "{0} got no reply after {1} attempts; outcome UNKNOWN, reconcile (correlationId {2})",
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
        log.log(WARNING, "{0} attempt {1} (correlationId {2}) was not sent: {3}",
                operation.id(), envelope.attempt(), envelope.correlationId(), failure.toString());
    }

    /** State of one logical request across its attempts. */
    private static final class InFlight {
        final KafkaOperation operation;
        final String key;
        final AtomicInteger attemptsSent = new AtomicInteger();
        volatile ScheduledFuture<?> timeout;

        InFlight(KafkaOperation operation, String key) {
            this.operation = operation;
            this.key = key;
        }
    }
}
