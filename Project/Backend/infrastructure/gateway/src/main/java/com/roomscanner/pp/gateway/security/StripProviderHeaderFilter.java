package com.roomscanner.pp.gateway.security;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Services trust {@code X-Provider-Id} to say which provider is calling, so a client must never be able to send it.
 * This filter drops it from every request before anything else runs; the gateway sets it again only after it knows
 * who the caller is ({@link SessionCheckFilter}) or, in development, from {@link DevProviderHeaderFilter}.
 */
@Component
class StripProviderHeaderFilter implements GlobalFilter, Ordered {

    static final int ORDER = Ordered.HIGHEST_PRECEDENCE;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        var request = exchange.getRequest().mutate()
                .headers(headers -> headers.remove(ProviderIdHeader.NAME))
                .build();
        return chain.filter(exchange.mutate().request(request).build());
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
