package com.roomscanner.pp.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

class DiscoveryStartupTest {

    @Test
    void startsWhenBothCredentialsAreSet() {
        try (ConfigurableApplicationContext context = start("EUREKA_USERNAME=pp", "EUREKA_PASSWORD=secret")) {
            assertThat(context.isRunning()).isTrue();
        }
    }

    @Test
    void failsWhenTheCredentialsAreMissing() {
        assertThatThrownBy(() -> start()).hasStackTraceContaining("EUREKA_USERNAME");
    }

    @Test
    void failsWhenTheUsernameIsEmpty() {
        assertThatThrownBy(() -> start("EUREKA_USERNAME=", "EUREKA_PASSWORD=secret"))
                .hasStackTraceContaining("must both be set and not blank");
    }

    @Test
    void failsWhenThePasswordIsEmpty() {
        assertThatThrownBy(() -> start("EUREKA_USERNAME=pp", "EUREKA_PASSWORD="))
                .hasStackTraceContaining("must both be set and not blank");
    }

    @Test
    void failsWhenThePasswordIsOnlySpaces() {
        assertThatThrownBy(() -> start("EUREKA_USERNAME=pp", "EUREKA_PASSWORD=   "))
                .hasStackTraceContaining("must both be set and not blank");
    }

    private static ConfigurableApplicationContext start(String... properties) {
        return new SpringApplicationBuilder(DiscoveryApplication.class)
                .properties("server.port=0")
                .properties(properties)
                .run();
    }
}
