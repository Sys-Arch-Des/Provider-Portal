package com.roomscanner.pp.gateway.error;

import com.roomscanner.pp.gateway.GatewayProperties;
import io.netty.handler.timeout.WriteTimeoutHandler;
import java.util.concurrent.TimeUnit;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** How long any service may take to answer a request, so that one that hangs does not keep the caller waiting. */
@Configuration(proxyBeanMethods = false)
class ResponseLimit {

    /**
     * Not {@code httpclient.response-timeout}: that one starts with the request, so it would also cut off a photo that
     * a slow connection is still sending. This one starts when the whole request is written to the service.
     *
     * <p>A service that hangs also stops reading, so a large photo is never written completely. That is why each write
     * to the service has the same limit. The wait for the browser's next part is not a write and does not count.
     */
    @Bean
    HttpClientCustomizer responseLimitCustomizer(GatewayProperties properties) {
        var limit = properties.responseTimeout();
        return http -> http.responseTimeout(limit)
                .doOnConnected(service -> service.addHandlerLast(
                        new WriteTimeoutHandler(limit.toMillis(), TimeUnit.MILLISECONDS)));
    }
}
