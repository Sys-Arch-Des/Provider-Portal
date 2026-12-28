package com.roomscanner.pp.gateway.error;

import com.roomscanner.pp.gateway.GatewayProperties;
import org.springframework.cloud.gateway.config.HttpClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** How long any service may take to answer a request, so that one that hangs does not keep the caller waiting. */
@Configuration(proxyBeanMethods = false)
class ResponseLimit {

    /**
     * Not {@code httpclient.response-timeout}: that one starts with the request, so it would also cut off a photo that
     * a slow connection is still sending. This one starts when the service has the whole request.
     */
    @Bean
    HttpClientCustomizer responseLimitCustomizer(GatewayProperties properties) {
        return http -> http.responseTimeout(properties.responseTimeout());
    }
}
