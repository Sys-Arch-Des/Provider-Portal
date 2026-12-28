package com.roomscanner.pp.gateway.login;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** The registered copies of Account Service, for a caller that goes on to the next one when a copy is stopped. */
@Component
public class AccountServiceCopies {

    static final String SERVICE_ID = "account-service";

    private final LoadBalancerClientFactory loadBalancers;
    private final LoginCircuits circuits;
    private final AtomicInteger turn = new AtomicInteger();

    AccountServiceCopies(LoadBalancerClientFactory loadBalancers, LoginCircuits circuits) {
        this.loadBalancers = loadBalancers;
        this.circuits = circuits;
    }

    /** Starts with a different copy each time. */
    Mono<List<ServiceInstance>> inTurn() {
        return loadBalancers.getInstance(SERVICE_ID, ServiceInstanceListSupplier.class).get().next().map(registered -> {
            var copies = new ArrayList<>(registered);
            if (!copies.isEmpty()) {
                Collections.rotate(copies, Math.floorMod(turn.getAndIncrement(), copies.size()));
            }
            return copies;
        });
    }

    /** The same, but copies that sign-in skips come last. They are still tried, because only a sign-in closes a circuit. */
    public Mono<List<ServiceInstance>> openCircuitsLast() {
        return inTurn().map(copies -> copies.stream()
                .sorted(Comparator.comparing(copy -> circuits.of(copy).getState() == CircuitBreaker.State.OPEN))
                .toList());
    }

    /** The copy has not seen the request: it refused the connection, or nothing at its address accepted one. */
    static boolean neverConnected(Throwable error) {
        return error instanceof ConnectException || error instanceof NoRouteToHostException;
    }
}
