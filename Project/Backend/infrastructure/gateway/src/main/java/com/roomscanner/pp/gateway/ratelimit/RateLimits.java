package com.roomscanner.pp.gateway.ratelimit;

import com.roomscanner.pp.gateway.error.ErrorResponses;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** BE-U04: how many requests one caller may send. Over the limit the answer is {@code 429} with {@code Retry-After}. */
@Component
public class RateLimits {

    private static final String KEY = "pp:rate:";

    private final RequestCounts counts;
    private final ClientAddress addresses;
    private final RateLimitProperties limits;
    private final ErrorResponses errors;

    RateLimits(RequestCounts counts, ClientAddress addresses, RateLimitProperties limits, ErrorResponses errors) {
        this.counts = counts;
        this.addresses = addresses;
        this.limits = limits;
        this.errors = errors;
    }

    /** @param providerId from the gateway's own check of the session, never from the caller */
    public Mono<Void> forProvider(String providerId, ServerWebExchange exchange, Supplier<Mono<Void>> next) {
        return count("provider:" + providerId, limits.provider(), exchange, next);
    }

    public Mono<Void> forAddress(ServerWebExchange exchange, Supplier<Mono<Void>> next) {
        return count("address:" + address(exchange), limits.address(), exchange, next);
    }

    public Mono<Void> forSignIn(ServerWebExchange exchange, Supplier<Mono<Void>> next) {
        return count("sign-in:" + address(exchange), limits.signIn(), exchange, next);
    }

    /**
     * Goes on unless this address has already sent as many requests without a usable token as it may. Called before the
     * session check, so made-up tokens cannot keep Account Service busy. They have a count of their own: the public
     * routes of a busy office do not use it up.
     *
     * <p>The count grows only after the check, so requests that arrive together can all pass, once in each window. To
     * count first and take good tokens back would close that gap, but then many good requests at once, or requests that a
     * browser cancels during the check, could block an honest address.
     */
    public Mono<Void> beforeSessionCheck(ServerWebExchange exchange, Supplier<Mono<Void>> check) {
        return counts.read(refused(exchange)).flatMap(sent -> sent.requests() >= limits.address()
                ? errors.tooManyRequests(exchange, sent.left())
                : check.get());
    }

    /** Counts a request that had no usable token, then answers it. */
    public Mono<Void> afterRefusal(ServerWebExchange exchange, Supplier<Mono<Void>> answer) {
        return counts.add(refused(exchange)).flatMap(counted -> answer.get());
    }

    private Mono<Void> count(String caller, int limit, ServerWebExchange exchange, Supplier<Mono<Void>> next) {
        return counts.add(KEY + caller).flatMap(sent -> sent.requests() > limit
                ? errors.tooManyRequests(exchange, sent.left())
                : next.get());
    }

    private String refused(ServerWebExchange exchange) {
        return KEY + "refused:" + address(exchange);
    }

    private String address(ServerWebExchange exchange) {
        return addresses.of(exchange.getRequest());
    }
}
