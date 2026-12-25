package com.roomscanner.pp.gateway.login;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.internal.CircuitBreakerStateMachine;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.stereotype.Component;

/** One circuit for each copy of Account Service, named after its address. A copy at a new address starts closed. */
@Component
class LoginCircuits {

    private static final Logger log = LoggerFactory.getLogger(LoginCircuits.class);

    private final Map<String, CircuitBreaker> circuits = new ConcurrentHashMap<>();
    private final CircuitBreakerConfig config;
    private final Clock clock;

    LoginCircuits(LoginCircuitProperties properties, Clock clock) {
        // All of the last N calls failed, which is N failures in a row: any answer in between keeps the circuit closed.
        this.config = CircuitBreakerConfig.custom()
                .slidingWindow(properties.failures(), properties.failures(), CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .failureRateThreshold(100)
                .waitDurationInOpenState(properties.openFor())
                .permittedNumberOfCallsInHalfOpenState(1)
                .build();
        this.clock = clock;
    }

    CircuitBreaker of(ServiceInstance instance) {
        return circuits.computeIfAbsent(instance.getHost() + ":" + instance.getPort(), this::create);
    }

    private CircuitBreaker create(String address) {
        // CircuitBreaker.of() takes no clock; this constructor is the one that does.
        var circuit = new CircuitBreakerStateMachine(address, config, clock);
        circuit.getEventPublisher().onStateTransition(event -> log.warn("Sign-in circuit of Account Service at {}: {}",
                address, event.getStateTransition()));
        return circuit;
    }
}
