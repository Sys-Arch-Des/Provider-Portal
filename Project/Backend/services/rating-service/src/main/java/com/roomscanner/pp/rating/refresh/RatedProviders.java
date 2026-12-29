package com.roomscanner.pp.rating.refresh;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * The providers whose rating Search needs (M2-64 review), in {@code rated_provider}. A provider is added by its first
 * room event and is due at once; after each turn it is due again {@code rating.refresh.interval} later.
 */
@Repository
class RatedProviders {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    RatedProviders(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Adds a provider, due at once. A provider already known keeps its turn. */
    void add(UUID providerId) {
        jdbc.update("INSERT INTO rated_provider (provider_id, next_refresh_at) VALUES (?, ?) "
                + "ON CONFLICT (provider_id) DO NOTHING", providerId, Timestamp.from(clock.instant()));
    }

    /**
     * Brings a provider's next turn forward to {@code delay} from now, for a provider CP did not answer (M2-64 review):
     * it is asked again in minutes, not after a full interval. A turn that is already sooner is kept.
     */
    void retrySoon(UUID providerId, Duration delay) {
        var next = Timestamp.from(clock.instant().plus(delay));
        jdbc.update("UPDATE rated_provider SET next_refresh_at = ? WHERE provider_id = ? AND next_refresh_at > ?",
                next, providerId, next);
    }

    /**
     * Takes up to {@code limit} due providers, oldest turn first, and moves their next turn {@code interval} on in the
     * same statement. {@code SKIP LOCKED}: two Rating Service copies never take the same provider.
     */
    List<UUID> takeDue(int limit, Duration interval) {
        var now = clock.instant();
        return jdbc.queryForList("""
                UPDATE rated_provider SET next_refresh_at = ?
                WHERE provider_id IN (SELECT provider_id FROM rated_provider WHERE next_refresh_at <= ?
                                      ORDER BY next_refresh_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING provider_id
                """, UUID.class, Timestamp.from(now.plus(interval)), Timestamp.from(now), limit);
    }
}
