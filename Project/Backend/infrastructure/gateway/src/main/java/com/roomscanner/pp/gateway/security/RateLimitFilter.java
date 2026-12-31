package com.roomscanner.pp.gateway.security;

import com.roomscanner.pp.gateway.ratelimit.RateLimits;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Limits every request that is about to go to a service: per provider when signed in, per address otherwise. A route
 * whose metadata in application.yml says {@code rate-limit: sign-in} has the stricter limit.
 */
@Component
class RateLimitFilter implements GlobalFilter, Ordered {

    private static final String METADATA = "rate-limit";
    private static final String SIGN_IN = "sign-in";

    private final RateLimits limits;

    RateLimitFilter(RateLimits limits) {
        this.limits = limits;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String providerId = exchange.getRequest().getHeaders().getFirst(ProviderIdHeader.NAME);
        if (providerId != null) {
            return limits.forProvider(providerId, exchange, () -> chain.filter(exchange));
        }
        return isSignIn(exchange)
                ? limits.forSignIn(exchange, () -> chain.filter(exchange))
                : limits.forAddress(exchange, () -> chain.filter(exchange));
    }

    private static boolean isSignIn(ServerWebExchange exchange) {
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        return route != null && SIGN_IN.equals(route.getMetadata().get(METADATA));
    }

    /** Right after the filters that set X-Provider-Id, so the header is there and was not sent by the caller. */
    @Override
    public int getOrder() {
        return StripProviderHeaderFilter.ORDER + 2;
    }
}
