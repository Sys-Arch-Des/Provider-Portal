package com.roomscanner.pp.gateway.login;

import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code pp.gateway.login-circuit}. The defaults are the ones ADR-10 proposes for the demo.
 *
 * @param failures sign-ins in a row that a copy of Account Service does not answer before its circuit opens
 * @param openFor how long the copy is skipped before one sign-in probes it
 * @param responseTimeout how long a copy may take to answer a sign-in
 */
@Validated
@ConfigurationProperties("pp.gateway.login-circuit")
record LoginCircuitProperties(@DefaultValue("3") @Min(1) int failures,
                              @DefaultValue("10s") Duration openFor,
                              @DefaultValue("5s") Duration responseTimeout) {
}
