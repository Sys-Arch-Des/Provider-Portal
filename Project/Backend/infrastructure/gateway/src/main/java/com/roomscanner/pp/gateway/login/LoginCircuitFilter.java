package com.roomscanner.pp.gateway.login;

import com.roomscanner.pp.gateway.error.ErrorResponses;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerUriTools;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ReactiveLoadBalancerClientFilter;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * PP-LOGIN-U06, BE-U08: sends a sign-in to a copy of Account Service whose circuit is not open. When no copy can take
 * it, the caller gets the gateway's {@code 503} with {@code Retry-After} at once.
 *
 * <p>Only a copy that does not answer counts as failed: a refused or broken connection, or a timeout. Every HTTP answer
 * counts as working. A {@code 401} is a wrong password, and a {@code 503} is one database shard or one account being
 * moved, so opening the circuit for it would also stop accounts that can still sign in.
 *
 * <p>A sign-in that could not connect goes on to the next copy, because it reached nobody. One that connected and got no
 * answer does not: the copy may have counted a wrong password already, and a second copy would count it again.
 *
 * <p>Google sign-in also goes on to the next copy when it could not connect, and tries copies with an open circuit last.
 * It has a longer response timeout and never changes a circuit, because Account Service waits for Google meanwhile.
 */
@Component
class LoginCircuitFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(LoginCircuitFilter.class);

    private static final String LOGIN = "/api/v1/auth/login";
    private static final String GOOGLE = "/api/v1/auth/google/";
    private static final int MAX_BODY_BYTES = 16 * 1024;

    private final LoginCircuits circuits;
    private final LoadBalancerClientFactory loadBalancers;
    private final ErrorResponses errors;
    private final Duration responseTimeout;
    private final Duration googleResponseTimeout;
    private final Duration openFor;
    private final AtomicInteger turn = new AtomicInteger();

    LoginCircuitFilter(LoginCircuits circuits, LoadBalancerClientFactory loadBalancers, ErrorResponses errors,
                       LoginCircuitProperties properties) {
        this.circuits = circuits;
        this.loadBalancers = loadBalancers;
        this.errors = errors;
        this.responseTimeout = properties.responseTimeout();
        this.googleResponseTimeout = properties.googleResponseTimeout();
        this.openFor = properties.openFor();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        URI target = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        boolean google = exchange.getRequest().getPath().value().startsWith(GOOGLE);
        if (!(google || isSignIn(exchange)) || target == null || !"lb".equals(target.getScheme())) {
            return chain.filter(exchange);
        }
        return withWholeBody(exchange).flatMap(ready -> copiesOf(target.getHost()).flatMap(copies -> google
                        ? sendGoogleToNext(openCircuitsLast(copies), ready, chain)
                        : sendToNext(copies.iterator(), ready, chain)))
                .onErrorResume(DataBufferLimitException.class, tooLarge -> errors.bodyTooLarge(exchange));
    }

    private static boolean isSignIn(ServerWebExchange exchange) {
        return exchange.getRequest().getMethod() == HttpMethod.POST
                && LOGIN.equals(exchange.getRequest().getPath().value());
    }

    /**
     * Reads the body before a copy is chosen, so the response timeout measures the copy and not a slow browser, and the
     * body can be sent again when a copy refuses the connection.
     */
    private static Mono<ServerWebExchange> withWholeBody(ServerWebExchange exchange) {
        return DataBufferUtils.join(exchange.getRequest().getBody(), MAX_BODY_BYTES)
                .map(LoginCircuitFilter::toBytes)
                .defaultIfEmpty(new byte[0])
                .map(body -> exchange.mutate().request(new ServerHttpRequestDecorator(exchange.getRequest()) {
                    @Override
                    public Flux<DataBuffer> getBody() {
                        return body.length == 0 ? Flux.empty()
                                : Flux.defer(() -> Flux.just(exchange.getResponse().bufferFactory().wrap(body)));
                    }
                }).build());
    }

    private static byte[] toBytes(DataBuffer buffer) {
        byte[] bytes = new byte[buffer.readableByteCount()];
        buffer.read(bytes);
        DataBufferUtils.release(buffer);
        return bytes;
    }

    /** The registered copies, starting with a different one each time. */
    private Mono<List<ServiceInstance>> copiesOf(String serviceId) {
        return loadBalancers.getInstance(serviceId, ServiceInstanceListSupplier.class).get().next().map(registered -> {
            var copies = new ArrayList<>(registered);
            if (!copies.isEmpty()) {
                Collections.rotate(copies, Math.floorMod(turn.getAndIncrement(), copies.size()));
            }
            return copies;
        });
    }

    private Mono<Void> sendToNext(Iterator<ServiceInstance> copies, ServerWebExchange exchange, GatewayFilterChain chain) {
        while (copies.hasNext()) {
            ServiceInstance copy = copies.next();
            CircuitBreaker circuit = circuits.of(copy);
            if (circuit.tryAcquirePermission()) {
                return send(copy, circuit, copies, exchange, chain);
            }
        }
        return unavailable(exchange);
    }

    private Mono<Void> send(ServiceInstance copy, CircuitBreaker circuit, Iterator<ServiceInstance> others,
                            ServerWebExchange exchange, GatewayFilterChain chain) {
        choose(copy, exchange);
        // This filter runs inside the one that writes the response, so the chain ends when the copy's headers arrive.
        return chain.filter(exchange)
                .timeout(responseTimeout)
                .doOnSuccess(answered -> circuit.onSuccess(0, TimeUnit.NANOSECONDS))
                .doOnCancel(circuit::releasePermission) // the browser went away, which says nothing about the copy
                .onErrorResume(error -> {
                    if (!isNoAnswer(error)) {
                        circuit.releasePermission();
                        return Mono.error(error);
                    }
                    circuit.onError(0, TimeUnit.NANOSECONDS, error);
                    log.warn("Account Service at {} did not answer a sign-in: {}", circuit.getName(), error.toString());
                    ServerWebExchangeUtils.reset(exchange);
                    return neverConnected(error) ? sendToNext(others, exchange, chain) : unavailable(exchange);
                });
    }

    private Iterator<ServiceInstance> openCircuitsLast(List<ServiceInstance> copies) {
        return copies.stream()
                .sorted(Comparator.comparing(copy -> circuits.of(copy).getState() == CircuitBreaker.State.OPEN))
                .iterator();
    }

    private Mono<Void> sendGoogleToNext(Iterator<ServiceInstance> copies, ServerWebExchange exchange,
                                        GatewayFilterChain chain) {
        if (!copies.hasNext()) {
            return unavailable(exchange);
        }
        ServiceInstance copy = copies.next();
        choose(copy, exchange);
        return chain.filter(exchange).timeout(googleResponseTimeout).onErrorResume(LoginCircuitFilter::isNoAnswer, error -> {
            log.warn("Account Service at {}:{} did not answer a Google sign-in request: {}", copy.getHost(),
                    copy.getPort(), error.toString());
            ServerWebExchangeUtils.reset(exchange);
            return neverConnected(error) ? sendGoogleToNext(copies, exchange, chain) : unavailable(exchange);
        });
    }

    private static void choose(ServiceInstance copy, ServerWebExchange exchange) {
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR,
                LoadBalancerUriTools.reconstructURI(copy, exchange.getRequest().getURI()));
    }

    /** The copy has not seen the sign-in: it refused the connection, or nothing at its address accepted one. */
    static boolean neverConnected(Throwable error) {
        return error instanceof ConnectException || error instanceof NoRouteToHostException;
    }

    private static boolean isNoAnswer(Throwable error) {
        return error instanceof IOException || error instanceof TimeoutException;
    }

    /** Asks the caller to wait as long as a circuit stays open, because an earlier retry could be refused again. */
    private Mono<Void> unavailable(ServerWebExchange exchange) {
        return errors.unavailable(exchange, openFor);
    }

    /** Just before the load balancer, which leaves a request alone once its copy is chosen. */
    @Override
    public int getOrder() {
        return ReactiveLoadBalancerClientFilter.LOAD_BALANCER_CLIENT_FILTER_ORDER - 1;
    }
}
