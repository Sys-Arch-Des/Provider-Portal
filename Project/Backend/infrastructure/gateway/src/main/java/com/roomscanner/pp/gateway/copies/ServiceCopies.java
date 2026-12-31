package com.roomscanner.pp.gateway.copies;

import com.roomscanner.pp.gateway.error.ErrorResponses;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerUriTools;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** The registered copies of a service, for a caller that goes on to the next one when a copy is stopped. */
@Component
public class ServiceCopies {

    private static final Logger log = LoggerFactory.getLogger(ServiceCopies.class);

    private final LoadBalancerClientFactory loadBalancers;
    private final ErrorResponses errors;
    /** One turn for each service. Every request also asks Account Service, so with a shared turn one copy gets them all. */
    private final Map<String, AtomicInteger> turns = new ConcurrentHashMap<>();

    ServiceCopies(LoadBalancerClientFactory loadBalancers, ErrorResponses errors) {
        this.loadBalancers = loadBalancers;
        this.errors = errors;
    }

    /** Starts with a different copy each time. */
    public Mono<List<ServiceInstance>> inTurn(String serviceId) {
        return loadBalancers.getInstance(serviceId, ServiceInstanceListSupplier.class).get().next().map(registered -> {
            var copies = new ArrayList<>(registered);
            if (!copies.isEmpty()) {
                int turn = turns.computeIfAbsent(serviceId, id -> new AtomicInteger()).getAndIncrement();
                Collections.rotate(copies, Math.floorMod(turn, copies.size()));
            }
            return copies;
        });
    }

    /**
     * Goes on to the next copy only while none has seen the request. The body is sent only once a connection is open, so
     * a refused one leaves it unread for the next copy.
     */
    public Mono<Void> sendUntilConnected(Iterator<ServiceInstance> copies, ServerWebExchange exchange,
                                         GatewayFilterChain chain) {
        if (!copies.hasNext()) {
            return errors.unavailable(exchange);
        }
        ServiceInstance copy = copies.next();
        choose(copy, exchange);
        return chain.filter(exchange).onErrorResume(ServiceCopies::neverConnected, error -> {
            log.warn("{} at {}:{} could not be reached: {}", copy.getServiceId(), copy.getHost(), copy.getPort(),
                    error.toString());
            ServerWebExchangeUtils.reset(exchange);
            return sendUntilConnected(copies, exchange, chain);
        });
    }

    /** Sends the request to this copy. The load balancer leaves it alone after that. */
    public static void choose(ServiceInstance copy, ServerWebExchange exchange) {
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR,
                LoadBalancerUriTools.reconstructURI(copy, exchange.getRequest().getURI()));
    }

    /** The copy has not seen the request: it refused the connection, or nothing at its address accepted one. */
    public static boolean neverConnected(Throwable error) {
        return error instanceof ConnectException || error instanceof NoRouteToHostException;
    }
}
