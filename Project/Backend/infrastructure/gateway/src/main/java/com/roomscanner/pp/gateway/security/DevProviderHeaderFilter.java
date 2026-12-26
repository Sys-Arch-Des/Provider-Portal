package com.roomscanner.pp.gateway.security;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Development only (profile {@code dev}): no token is checked and every request is treated as coming from one
 * test provider, so services can be tried through the gateway without signing in. Never active without the profile. The id must be a valid
 * UUID or the gateway does not start, so a mistyped value is noticed straight away.
 */
@Component
@Profile("dev")
class DevProviderHeaderFilter implements GlobalFilter, Ordered {

    private final String providerId;

    DevProviderHeaderFilter(@Value("${pp.gateway.dev-provider-id:}") String providerId) {
        try {
            this.providerId = UUID.fromString(providerId).toString();
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("DEV_PROVIDER_ID must be a UUID when the dev profile is active", e);
        }
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        var request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(ProviderIdHeader.NAME, providerId))
                .build();
        return chain.filter(exchange.mutate().request(request).build());
    }

    /** Right after the strip filter, so the value set here is the one that reaches the service. */
    @Override
    public int getOrder() {
        return StripProviderHeaderFilter.ORDER + 1;
    }
}
