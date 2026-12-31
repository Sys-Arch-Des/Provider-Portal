package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class SessionTokensTest {
    private static final Instant NOW = Instant.parse("2026-12-22T03:00:00Z");

    private final MutableClock clock = new MutableClock(NOW);
    private final String accessKey = TestKeys.random();
    private final String refreshKey = TestKeys.random();
    private final SessionTokens.Access access = new SessionTokens.Access(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), "RECEPTIONIST", null, NOW.plusSeconds(900));

    @Test
    void readsBackAnAccessTokenUntilItExpires() {
        var tokens = new SessionTokens(accessKey, refreshKey, clock);
        String token = tokens.encrypt(access);
        assertThat(tokens.readAccess(token)).contains(access);
        clock.advance(Duration.ofSeconds(900));
        assertThat(tokens.readAccess(token)).isEmpty();
    }

    @Test
    void rejectsATokenEncryptedWithAnotherKeyOrAltered() {
        var tokens = new SessionTokens(accessKey, refreshKey, clock);
        String foreign = new SessionTokens(TestKeys.random(), refreshKey, clock).encrypt(access);
        assertThat(tokens.readAccess(foreign)).isEmpty();

        String[] parts = tokens.encrypt(access).split("\\.", -1);
        parts[3] = (parts[3].charAt(0) == 'A' ? 'B' : 'A') + parts[3].substring(1);
        assertThat(tokens.readAccess(String.join(".", parts))).isEmpty();
    }

    @Test
    void refusesReusedOrShortKeys() {
        assertThatThrownBy(() -> new SessionTokens(accessKey, accessKey, clock))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining(accessKey);
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> new SessionTokens(accessKey, shortKey, clock))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining(shortKey);
    }

    @Test
    void isUnavailableWithoutBothKeys() {
        assertThatThrownBy(() -> new SessionTokens(accessKey, "", clock).requireConfigured())
                .isInstanceOfSatisfying(RegistrationFailure.class,
                        failure -> assertThat(failure.status).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
