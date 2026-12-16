package com.roomscanner.pp.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Min;

/**
 * Gateway settings under {@code pp.gateway}.
 *
 * @param retryAfterSeconds seconds sent in {@code Retry-After} when a service cannot be reached (BE-U07)
 */
@Validated
@ConfigurationProperties("pp.gateway")
public record GatewayProperties(@DefaultValue("5") @Min(1) int retryAfterSeconds) {
}
