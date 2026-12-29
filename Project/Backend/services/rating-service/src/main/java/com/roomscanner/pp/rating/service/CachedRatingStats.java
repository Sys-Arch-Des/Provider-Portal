package com.roomscanner.pp.rating.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.messaging.Topics;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * CP-02 statistics with a cache in {@code provider_rating_cache} (M2-38c, PP-RATING-U01/U02). The summary API uses
 * this instead of asking CP on every page load.
 *
 * <ul>
 *   <li>A row that has not expired is the answer: no request is sent.</li>
 *   <li>Otherwise PP asks CP (D1 resends in pp-messaging), logs the request in {@code rating_request}, and keeps CP's
 *       answer for {@code rating.cache.ttl} (10 minutes). Several misses for one provider at the same time share one
 *       request.</li>
 *   <li>A refusal or no reply is returned as is and is never cached, so a failure is never shown as "no ratings" and
 *       the next page load asks again. An expired row is not served instead: the provider sees "Try again".</li>
 * </ul>
 *
 * <p>CP's whole reply is kept as JSON in {@code statistics}, so the cached answer is exactly what CP sent (averages,
 * counts, preset percentages); {@code overall_average} and {@code overall_count} are copies for queries. A row is
 * stamped with the time the request was made, so a slow older reply never replaces a newer one. Callers get CP's
 * answer before the cache is written, on the rating workers, never on pp-messaging's reply listener thread. A database
 * that cannot be reached only costs a cache miss: Hikari gives up after 2 s
 * ({@code spring.datasource.hikari.connection-timeout}) and a query that hangs after 5 s ({@code socketTimeout}). The review list
 * is not cached ({@code comments} stays empty): it is paged by CP and must drop an archived review at once.
 *
 * <p>M2-64: when a new answer replaces the row, a {@code provider.rating.updated} event is written to the outbox in the
 * same transaction, and the relay publishes it on pp.rating.events for Search. So Search gets every answer the cache
 * keeps and nothing else: a refusal or no reply publishes nothing, and Search keeps the last known rating.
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
    private final ExecutorService workers;
    private final Duration ttl;
    private final TransactionTemplate transactions;
    private final OutboxWriter outbox;
    private final ConcurrentMap<UUID, CompletableFuture<RatingStatsResult>> inFlight = new ConcurrentHashMap<>();

    CachedRatingStats(RatingStatsClient cp, RatingRequestLog requests, JdbcTemplate jdbc, ObjectMapper json,
                      Clock clock, @Qualifier("ratingWorkers") ExecutorService workers,
                      @Value("${rating.cache.ttl:10m}") Duration ttl, PlatformTransactionManager transactions,
                      OutboxWriter outbox) {
        this.cp = cp;
        this.requests = requests;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.workers = workers;
        this.ttl = ttl;
        this.transactions = new TransactionTemplate(transactions);
        this.outbox = outbox;
    }

    @Override
    public CompletableFuture<RatingStatsResult> fetch(UUID providerId) {
        Optional<RatingStatistics> cached = fresh(providerId);
        if (cached.isPresent()) {
            return CompletableFuture.completedFuture(new RatingStatsResult.Found(null, cached.get(), 0));
        }
        CompletableFuture<RatingStatsResult> mine = new CompletableFuture<>();
        CompletableFuture<RatingStatsResult> running = inFlight.putIfAbsent(providerId, mine);
        if (running != null) {
            return running;
        }
        try {
            ask(providerId, mine);
        } catch (RuntimeException failure) {
            inFlight.remove(providerId, mine);
            mine.completeExceptionally(failure); // a caller that joined in the meantime gets the failure at once
            throw failure;
        }
        return mine;
    }

    /**
     * Asks CP and answers every caller of this request with CP's result before anything is written. The answer is
     * handed over on the rating workers, never on pp-messaging's reply listener thread; the log and the cache are
     * written after it, so a slow or paused database delays only those writes. A found answer stays shared until it is
     * cached, so a caller that joins late gets it at once instead of asking CP again; a failure is never shared on, so
     * the next caller asks CP again.
     */
    private void ask(UUID providerId, CompletableFuture<RatingStatsResult> mine) {
        Instant askedAt = clock.instant();
        RatingRequestLog.Entry entry = requests.start(providerId, RatingScope.STATS);
        cp.fetch(providerId, entry.correlationId()).whenCompleteAsync((result, failure) -> {
            try {
                if (!(result instanceof RatingStatsResult.Found)) {
                    inFlight.remove(providerId, mine);
                }
                if (failure != null) {
                    mine.completeExceptionally(failure);
                    return;
                }
                mine.complete(result);
                record(providerId, entry, askedAt, result);
            } finally {
                inFlight.remove(providerId, mine);
            }
        }, workers).whenComplete((ignored, failure) -> {
            if (failure != null) { // the workers refused the task (shutting down): never leave a caller waiting
                inFlight.remove(providerId, mine);
                mine.completeExceptionally(failure);
            }
        });
    }

    /** The cache is written before the log, so a request logged with its outcome has finished its cache write. */
    private void record(UUID providerId, RatingRequestLog.Entry entry, Instant askedAt, RatingStatsResult result) {
        switch (result) {
            case RatingStatsResult.Found found -> {
                store(providerId, found.statistics(), askedAt);
                requests.succeeded(entry, found.attempts());
            }
            case RatingStatsResult.Refused refused ->
                    requests.failed(entry, refused.attempts(), true, refused.error().code());
            case RatingStatsResult.Unavailable unavailable ->
                    requests.failed(entry, unavailable.attempts(), false, unavailable.reason());
        }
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

    /**
     * Keeps CP's answer, stamped with the time the request was made: a reply to an older request never replaces the
     * answer to a newer one. Only when the row is replaced is the answer published for Search, in the same transaction
     * (M2-64). A failed write only costs a cache miss, and then nothing is published.
     */
    private void store(UUID providerId, RatingStatistics statistics, Instant askedAt) {
        try {
            String body = json.writeValueAsString(statistics);
            transactions.executeWithoutResult(status -> {
                int replaced = jdbc.update("""
                        INSERT INTO provider_rating_cache (provider_id, overall_average, overall_count, statistics,
                                                           comments, fetched_at, expires_at)
                        VALUES (?, ?, ?, ?::jsonb, '[]'::jsonb, ?, ?)
                        ON CONFLICT (provider_id) DO UPDATE
                            SET overall_average = EXCLUDED.overall_average, overall_count = EXCLUDED.overall_count,
                                statistics = EXCLUDED.statistics, fetched_at = EXCLUDED.fetched_at,
                                expires_at = EXCLUDED.expires_at
                            WHERE provider_rating_cache.fetched_at < EXCLUDED.fetched_at
                        """, providerId, statistics.overall().average(), statistics.overall().count(), body,
                        Timestamp.from(askedAt), Timestamp.from(askedAt.plus(ttl)));
                if (replaced == 1) {
                    outbox.enqueueEvent(Topics.RATING_EVENTS, providerId.toString(), ProviderRatingUpdated.TYPE,
                            ProviderRatingUpdated.of(providerId, statistics, askedAt));
                }
            });
        } catch (DataAccessException | TransactionException | JsonProcessingException e) {
            log.warn("Rating cache not written for provider {}: {}", providerId, e.getClass().getSimpleName());
        }
    }
}
