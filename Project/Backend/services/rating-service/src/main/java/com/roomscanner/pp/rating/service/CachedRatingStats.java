package com.roomscanner.pp.rating.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.rating.cp.RatingStatistics;
import com.roomscanner.pp.rating.cp.RatingStatsClient;
import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.RatingStatsSource;
import com.roomscanner.pp.rating.domain.RatingScope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * CP-02 statistics with a cache in {@code provider_rating_cache} (M2-38c, PP-RATING-U01/U02). The summary API uses
 * this instead of asking CP on every page load.
 *
 * <ul>
 *   <li>A row that has not expired is the answer: no request is sent.</li>
 *   <li>Otherwise PP asks CP (D1 resends in pp-messaging), logs the request in {@code rating_request}, and keeps CP's
 *       answer for {@code rating.cache.ttl} (10 minutes).</li>
 *   <li>A refusal or no reply is returned as is and is never cached, so a failure is never shown as "no ratings" and
 *       the next page load asks again. An expired row is not served instead: the provider sees "Try again".</li>
 * </ul>
 *
 * <p>CP's whole reply is kept as JSON in {@code statistics}, so the cached answer is exactly what CP sent (averages,
 * counts, preset percentages); {@code overall_average} and {@code overall_count} are copies for queries. The review
 * list is not cached ({@code comments} stays empty): it is paged by CP and must drop an archived review at once.
 */
@Component
@Primary
class CachedRatingStats implements RatingStatsSource {

    private static final Logger log = LoggerFactory.getLogger(CachedRatingStats.class);

    private final RatingStatsClient cp;
    private final RatingRequestLog requests;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final Duration ttl;

    CachedRatingStats(RatingStatsClient cp, RatingRequestLog requests, JdbcTemplate jdbc, ObjectMapper json,
                      Clock clock, @Value("${rating.cache.ttl:10m}") Duration ttl) {
        this.cp = cp;
        this.requests = requests;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.ttl = ttl;
    }

    @Override
    public CompletableFuture<RatingStatsResult> fetch(UUID providerId) {
        Optional<RatingStatistics> cached = fresh(providerId);
        if (cached.isPresent()) {
            return CompletableFuture.completedFuture(new RatingStatsResult.Found(null, cached.get(), 0));
        }
        UUID correlationId = requests.start(providerId, RatingScope.STATS);
        return cp.fetch(providerId, correlationId).thenApply(result -> {
            switch (result) {
                case RatingStatsResult.Found found -> {
                    requests.succeeded(correlationId, found.attempts());
                    store(providerId, found.statistics());
                }
                case RatingStatsResult.Refused refused ->
                        requests.failed(correlationId, refused.attempts(), true, refused.error().code());
                case RatingStatsResult.Unavailable unavailable ->
                        requests.failed(correlationId, unavailable.attempts(), false, unavailable.reason());
            }
            return result;
        });
    }

    /** The cached statistics if they have not expired. A cache that cannot be read is treated as empty. */
    private Optional<RatingStatistics> fresh(UUID providerId) {
        try {
            List<String> rows = jdbc.queryForList(
                    "SELECT statistics::text FROM provider_rating_cache WHERE provider_id = ? AND expires_at > ?",
                    String.class, providerId, Timestamp.from(clock.instant()));
            if (rows.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(json.readValue(rows.getFirst(), RatingStatistics.class));
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("Rating cache not read for provider {}: {}", providerId, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** Keeps CP's answer. A newer row is never replaced by an older one; a failed write only costs a cache miss. */
    private void store(UUID providerId, RatingStatistics statistics) {
        Instant now = clock.instant();
        try {
            jdbc.update("""
                    INSERT INTO provider_rating_cache (provider_id, overall_average, overall_count, statistics,
                                                       comments, fetched_at, expires_at)
                    VALUES (?, ?, ?, ?::jsonb, '[]'::jsonb, ?, ?)
                    ON CONFLICT (provider_id) DO UPDATE
                        SET overall_average = EXCLUDED.overall_average, overall_count = EXCLUDED.overall_count,
                            statistics = EXCLUDED.statistics, fetched_at = EXCLUDED.fetched_at,
                            expires_at = EXCLUDED.expires_at
                        WHERE provider_rating_cache.fetched_at <= EXCLUDED.fetched_at
                    """, providerId, statistics.overall().average(), statistics.overall().count(),
                    json.writeValueAsString(statistics), Timestamp.from(now), Timestamp.from(now.plus(ttl)));
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("Rating cache not written for provider {}: {}", providerId, e.getClass().getSimpleName());
        }
    }
}
