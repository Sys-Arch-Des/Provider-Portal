package com.roomscanner.pp.gateway.ratelimit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code pp.gateway.rate-limit}. The limits are requests in one window, in all copies of the gateway.
 *
 * @param window how long a caller's requests are counted, from the first one
 * @param provider for each signed-in provider
 * @param address for each address, for requests without a sign-in
 * @param signIn for each address, for sign-in and registration
 * @param trustedProxies addresses or subnets whose {@code X-Forwarded-For} is believed ({@link ClientAddress})
 */
@Validated
@ConfigurationProperties("pp.gateway.rate-limit")
record RateLimitProperties(@DefaultValue("60s") @DurationMin(seconds = 1) Duration window,
                           @DefaultValue("600") @Min(1) int provider,
                           @DefaultValue("300") @Min(1) int address,
                           @DefaultValue("20") @Min(1) int signIn,
                           @DefaultValue List<String> trustedProxies,
                           @DefaultValue @Valid Redis redis) {

    /** @param timeout how long a request may wait for Redis before it goes on without being counted */
    record Redis(@DefaultValue("localhost") String host,
                 @DefaultValue("6379") int port,
                 @DefaultValue("") String password,
                 @DefaultValue("250ms") @DurationMin(millis = 1) Duration timeout) {
    }
}
