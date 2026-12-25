package com.roomscanner.pp.account;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Markers in the dedicated Redis for access tokens that must stop working before they expire. */
@Component
final class RevocationStore {
    private static final String SESSION = "pp:revoked:session:";
    private static final String ACCESS = "pp:revoked:access:";

    private final StringRedisTemplate redis;
    private final Clock clock;

    RevocationStore(@Qualifier("revocationRedis") StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    void revokeSession(UUID sessionId, Instant latestAccessExpiry) {
        mark(SESSION + sessionId, latestAccessExpiry);
    }

    void revokeAccess(UUID tokenId, Instant expiry) {
        mark(ACCESS + tokenId, expiry);
    }

    boolean isRevoked(UUID sessionId, UUID accessTokenId) {
        Long markers = redis.countExistingKeys(List.of(SESSION + sessionId, ACCESS + accessTokenId));
        return markers == null || markers > 0;
    }

    private void mark(String key, Instant expiry) {
        Duration remaining = Duration.between(clock.instant(), expiry);
        if (remaining.isPositive()) redis.opsForValue().set(key, "1", remaining);
    }
}
