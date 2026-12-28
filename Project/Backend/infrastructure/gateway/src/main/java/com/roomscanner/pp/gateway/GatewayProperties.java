package com.roomscanner.pp.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

import jakarta.validation.constraints.Min;

/**
 * Gateway settings under {@code pp.gateway}.
 *
 * @param retryAfterSeconds seconds sent in {@code Retry-After} when a service cannot be reached (BE-U07)
 * @param sessionCheckTimeout how long Account Service may take to check an access token before the caller gets a 503
 * @param responseTimeout how long any service may take to answer once it has the whole request, before a 504
 */
@Validated
@ConfigurationProperties("pp.gateway")
public record GatewayProperties(@DefaultValue("5") @Min(1) int retryAfterSeconds,
                                @DefaultValue("2s") Duration sessionCheckTimeout,
                                @DefaultValue("35s") Duration responseTimeout) {
}
