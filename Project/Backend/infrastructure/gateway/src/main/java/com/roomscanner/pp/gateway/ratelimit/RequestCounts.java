package com.roomscanner.pp.gateway.ratelimit;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.internal.CircuitBreakerStateMachine;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.StringCodec;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Counts requests in the shared Redis. A window starts with the first request and Redis deletes the count when it ends.
 *
 * <p>Without Redis nothing is counted and every request goes on ({@link Count#NONE}): the limits protect the portal from
 * too many requests, and an outage of Redis must not close it. A request waits for Redis at most the timeout. After three
 * failures in a row Redis is left alone for 5 seconds, then one request tries it again.
 */
@Component
class RequestCounts implements DisposableBean {

    static final int FAILURES = 3;
    static final Duration RETRY_AFTER = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(RequestCounts.class);

    // One script, so that a gateway that stops between the two commands cannot leave a count that never ends.
    private static final String ADD = """
            local requests = redis.call('INCR', KEYS[1])
            if requests == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return {requests, redis.call('PTTL', KEYS[1])}
            """;
    private static final String READ = """
            return {tonumber(redis.call('GET', KEYS[1]) or 0), redis.call('PTTL', KEYS[1])}
            """;

    private final Duration window;
    private final Duration timeout;
    private final CircuitBreaker circuit;
    private final RedisClient client;
    private final RedisURI address;
    /** The newest attempt to connect, which all requests share. Guarded by this object. */
    private CompletableFuture<StatefulRedisConnection<String, String>> connection;

    RequestCounts(RateLimitProperties properties, Clock clock) {
        var redis = properties.redis();
        this.window = properties.window();
        this.timeout = redis.timeout();
        this.circuit = circuit(clock);

        var uri = RedisURI.builder().withHost(redis.host()).withPort(redis.port()).withTimeout(timeout);
        if (!redis.password().isBlank()) {
            uri.withPassword(redis.password().toCharArray());
        }
        this.address = uri.build();
        this.client = RedisClient.create();
        client.setOptions(ClientOptions.builder()
                .autoReconnect(false) // the next request connects again, so nothing waits in a queue for Redis
                .socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
                .timeoutOptions(TimeoutOptions.builder().timeoutCommands(false).build()) // ask() has one limit for all steps
                .build());
    }

    /** Counts one request. */
    Mono<Count> add(String key) {
        return ask(ADD, key, String.valueOf(window.toMillis()));
    }

    /** The requests counted so far. */
    Mono<Count> read(String key) {
        return ask(READ, key);
    }

    private Mono<Count> ask(String script, String key, String... values) {
        return Mono.defer(() -> {
            if (!circuit.tryAcquirePermission()) {
                return Mono.just(Count.NONE);
            }
            // Finished also when the caller has gone away, so the circuit always learns how it went.
            return Mono.fromFuture(connection()
                    .thenCompose(redis ->
                            redis.async().<List<Long>>eval(script, ScriptOutputType.MULTI, new String[] {key}, values))
                    .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                    .handle((reply, failure) -> failure == null ? counted(reply) : notCounted(failure)), true);
        });
    }

    private Count counted(List<Long> reply) {
        circuit.onSuccess(0, TimeUnit.NANOSECONDS);
        return new Count(reply.get(0), Duration.ofMillis(Math.max(0, reply.get(1))));
    }

    private Count notCounted(Throwable failure) {
        if (circuit.getState() != State.OPEN) { // one line is enough for requests that failed together
            log.warn("Could not count a request in Redis, so it is not limited: {}", failure.toString());
        }
        circuit.onError(0, TimeUnit.NANOSECONDS, failure);
        return Count.NONE;
    }

    /** The open connection, or a new one when there is none. */
    private synchronized CompletableFuture<StatefulRedisConnection<String, String>> connection() {
        if (connection == null || connection.isDone() && !isOpen(connection)) {
            connection = client.connectAsync(StringCodec.UTF8, address).toCompletableFuture();
        }
        return connection;
    }

    private static boolean isOpen(CompletableFuture<StatefulRedisConnection<String, String>> finished) {
        return !finished.isCompletedExceptionally() && finished.join().isOpen();
    }

    /**
     * A connection whose other end is gone can look open for many minutes, so the next attempt needs a new one. An
     * attempt that is still going on is closed as soon as it succeeds.
     */
    private synchronized void closeConnection() {
        if (connection != null) {
            connection.thenAccept(StatefulRedisConnection::closeAsync);
        }
    }

    private CircuitBreaker circuit(Clock clock) {
        var circuit = new CircuitBreakerStateMachine("rate-limit-redis", CircuitBreakerConfig.custom()
                .slidingWindow(FAILURES, FAILURES, CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .failureRateThreshold(100)
                .waitDurationInOpenState(RETRY_AFTER)
                .permittedNumberOfCallsInHalfOpenState(1)
                .build(), clock);
        circuit.getEventPublisher().onStateTransition(event -> {
            State now = event.getStateTransition().getToState();
            if (now == State.OPEN) {
                closeConnection();
            } else if (now == State.CLOSED) {
                log.info("Redis answers again, so requests are limited again");
            }
        });
        return circuit;
    }

    @Override
    public void destroy() {
        client.shutdown(Duration.ZERO, Duration.ofSeconds(1));
    }

    /** @param left until the window ends */
    record Count(long requests, Duration left) {

        /** Nothing was counted, or Redis could not say. */
        static final Count NONE = new Count(0, Duration.ZERO);
    }
}
