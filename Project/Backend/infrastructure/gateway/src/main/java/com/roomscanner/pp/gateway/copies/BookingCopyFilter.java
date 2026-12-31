package com.roomscanner.pp.gateway.copies;

import java.net.URI;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ReactiveLoadBalancerClientFilter;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * PP-BOOK-U01: a request for Booking Service goes on to the next copy when one cannot be reached.
 *
 * <p>When it connected and got no answer, the error is passed on, because the copy may have approved or cancelled the
 * booking already.
 */
@Component
class BookingCopyFilter implements GlobalFilter, Ordered {

    private static final String SERVICE_ID = "booking-service";

    private final ServiceCopies copies;

    BookingCopyFilter(ServiceCopies copies) {
        this.copies = copies;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        URI target = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
        if (target == null || !"lb".equals(target.getScheme()) || !SERVICE_ID.equals(target.getHost())) {
            return chain.filter(exchange);
        }
        return copies.inTurn(SERVICE_ID).flatMap(all -> copies.sendUntilConnected(all.iterator(), exchange, chain));
    }

    /** Just before the load balancer, which leaves a request alone once its copy is chosen. */
    @Override
    public int getOrder() {
        return ReactiveLoadBalancerClientFilter.LOAD_BALANCER_CLIENT_FILTER_ORDER - 1;
    }
}
