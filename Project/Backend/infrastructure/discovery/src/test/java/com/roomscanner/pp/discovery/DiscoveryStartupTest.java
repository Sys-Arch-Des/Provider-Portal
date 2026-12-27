package com.roomscanner.pp.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

class DiscoveryStartupTest {

    @Test
    void startsWhenBothCredentialsAreSet() {
        try (ConfigurableApplicationContext context = start("--EUREKA_USERNAME=pp", "--EUREKA_PASSWORD=secret")) {
            assertThat(context.isRunning()).isTrue();
        }
    }

    @Test
    void failsWhenTheCredentialsAreMissing() {
        // Pointing the settings at a name that is never defined stands in for "variable not set", even if the shell exports one.
        assertThatThrownBy(() -> start("--pp.discovery.username=${EUREKA_USERNAME_NEVER_SET}", "--pp.discovery.password=${EUREKA_PASSWORD_NEVER_SET}"))
                .hasStackTraceContaining("EUREKA_USERNAME");
    }

    @Test
    void failsWhenTheUsernameIsEmpty() {
        assertThatThrownBy(() -> start("--EUREKA_USERNAME=", "--EUREKA_PASSWORD=secret"))
                .hasStackTraceContaining("must both be set and not blank");
    }

    @Test
    void failsWhenThePasswordIsEmpty() {
        assertThatThrownBy(() -> start("--EUREKA_USERNAME=pp", "--EUREKA_PASSWORD="))
                .hasStackTraceContaining("must both be set and not blank");
    }

    @Test
    void failsWhenThePasswordIsOnlySpaces() {
        assertThatThrownBy(() -> start("--EUREKA_USERNAME=pp", "--EUREKA_PASSWORD=   "))
                .hasStackTraceContaining("must both be set and not blank");
    }

    /** Command-line arguments rank above the environment and application.yml, so a login exported in the shell cannot change a test. */
    private static ConfigurableApplicationContext start(String... arguments) {
        List<String> all = new ArrayList<>(List.of("--server.port=0"));
        all.addAll(List.of(arguments));
        return new SpringApplicationBuilder(DiscoveryApplication.class).run(all.toArray(String[]::new));
    }
}
