package com.roomscanner.pp.gateway.security;

import com.roomscanner.pp.gateway.error.ErrorResponses;
import com.roomscanner.pp.gateway.ratelimit.RateLimits;
import com.roomscanner.pp.gateway.security.SessionClient.Refused;
import com.roomscanner.pp.gateway.security.SessionClient.Unavailable;
import com.roomscanner.pp.gateway.security.SessionClient.Verified;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * BE-U04: a request reaches a service only with a usable access token, and the service is told whose it is in
 * {@code X-Provider-Id}. Every route is checked unless its metadata in application.yml says {@code public: true}, so
 * a new route is protected by default. Each request is checked again, so a logout applies to the next one.
 * In development {@link DevProviderHeaderFilter} can supply the provider instead ({@link DevIdentity}).
 */
@Component
@Conditional(DevIdentity.Off.class)
class SessionCheckFilter implements GlobalFilter, Ordered {

    private static final String PUBLIC = "public";
    private static final String BEARER = "Bearer ";

    private final SessionClient sessions;
    private final RateLimits limits;
    private final ErrorResponses errors;

    SessionCheckFilter(SessionClient sessions, RateLimits limits, ErrorResponses errors) {
        this.sessions = sessions;
        this.limits = limits;
        this.errors = errors;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (isPublic(exchange)) {
            return chain.filter(exchange);
        }
        return limits.beforeSessionCheck(exchange, () -> check(exchange, chain));
    }

    private Mono<Void> check(ServerWebExchange exchange, GatewayFilterChain chain) {
        String authorization = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        // The scheme name is the same in any case (RFC 9110 §11.1).
        if (authorization == null || !authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return refuse(exchange);
        }
        return sessions.check(authorization).flatMap(check -> switch (check) {
            case Verified verified -> chain.filter(withProvider(exchange, verified));
            case Refused refused -> refuse(exchange);
            case Unavailable unavailable -> errors.unavailable(exchange);
        });
    }

    private Mono<Void> refuse(ServerWebExchange exchange) {
        return limits.afterRefusal(exchange, () -> errors.invalidSession(exchange));
    }

    private static boolean isPublic(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        return route != null && Boolean.parseBoolean(String.valueOf(route.getMetadata().get(PUBLIC)));
    }

    private static ServerWebExchange withProvider(ServerWebExchange exchange, Verified verified) {
        var request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(ProviderIdHeader.NAME, verified.providerId().toString()))
                .build();
        return exchange.mutate().request(request).build();
    }

    /** Right after the strip filter, so the value set here is the one that reaches the service. */
    @Override
    public int getOrder() {
        return StripProviderHeaderFilter.ORDER + 1;
    }
}
