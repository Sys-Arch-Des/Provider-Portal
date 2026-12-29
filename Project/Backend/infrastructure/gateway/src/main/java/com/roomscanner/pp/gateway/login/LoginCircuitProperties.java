package com.roomscanner.pp.gateway.login;

import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings under {@code pp.gateway.login-circuit}. The defaults are the ones proposed in
 * {@code Documents/registration-login/milestone-1-report.md}, "What happens when a login instance is unavailable".
 *
 * @param failures sign-ins in a row that a copy of Account Service does not answer before its circuit opens
 * @param openFor how long the copy is skipped before one sign-in probes it
 * @param responseTimeout how long a copy may take to answer a sign-in
 * @param googleResponseTimeout how long a copy may take to answer a Google request, longer than all its own waits
 */
@Validated
@ConfigurationProperties("pp.gateway.login-circuit")
record LoginCircuitProperties(@DefaultValue("3") @Min(1) int failures,
                              @DefaultValue("10s") Duration openFor,
                              @DefaultValue("5s") Duration responseTimeout,
                              @DefaultValue("25s") Duration googleResponseTimeout) {
}
