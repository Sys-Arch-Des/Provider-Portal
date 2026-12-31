package com.roomscanner.pp.gateway.login;

import com.roomscanner.pp.gateway.copies.ServiceCopies;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.Comparator;
import java.util.List;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** The registered copies of Account Service, for a caller that goes on to the next one when a copy is stopped. */
@Component
public class AccountServiceCopies {

    static final String SERVICE_ID = "account-service";

    private final ServiceCopies copies;
    private final LoginCircuits circuits;

    AccountServiceCopies(ServiceCopies copies, LoginCircuits circuits) {
        this.copies = copies;
        this.circuits = circuits;
    }

    /** Starts with a different copy each time. */
    Mono<List<ServiceInstance>> inTurn() {
        return copies.inTurn(SERVICE_ID);
    }

    /** The same, but copies that sign-in skips come last. They are still tried, because only a sign-in closes a circuit. */
    public Mono<List<ServiceInstance>> openCircuitsLast() {
        return inTurn().map(all -> all.stream()
                .sorted(Comparator.comparing(copy -> circuits.of(copy).getState() == CircuitBreaker.State.OPEN))
                .toList());
    }
}
