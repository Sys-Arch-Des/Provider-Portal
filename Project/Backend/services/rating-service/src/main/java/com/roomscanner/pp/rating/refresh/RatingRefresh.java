package com.roomscanner.pp.rating.refresh;

import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.RatingStatsSource;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Asks CP for the statistics of every provider with a room, each once per {@code rating.refresh.interval} (1 h), so
 * Search shows a rating for every provider (M2-64 review). It goes through the cache ({@link RatingStatsSource}): a
 * new answer is stored and published on pp.rating.events, a fresh cached answer was already published, and a failure
 * publishes nothing, so Search keeps the last rating. A provider without an answer is asked again after
 * {@code rating.refresh.retry-after} (5 minutes), not a full interval later.
 */
@Component
class RatingRefresh {

    private static final Logger log = LoggerFactory.getLogger(RatingRefresh.class);

    private final RatedProviders providers;
    private final RatingStatsSource ratings;
    private final Duration interval;
    private final int batchSize;
    private final Duration wait;
    private final Duration retryAfter;

    RatingRefresh(RatedProviders providers, RatingStatsSource ratings,
                  @Value("${rating.refresh.interval:PT1H}") Duration interval,
                  @Value("${rating.refresh.batch-size:50}") int batchSize,
                  @Value("${rating.refresh.wait:PT30S}") Duration wait,
                  @Value("${rating.refresh.retry-after:PT5M}") Duration retryAfter) {
        this.providers = providers;
        this.ratings = ratings;
        this.interval = interval;
        this.batchSize = batchSize;
        this.wait = wait;
        this.retryAfter = retryAfter;
    }

    /** One turn: the due providers, at most {@code batch-size}, asked at the same time. */
    @Scheduled(fixedDelayString = "${rating.refresh.tick:PT1M}", initialDelayString = "${rating.refresh.initial-delay:PT1M}")
    void refreshDue() {
        List<UUID> due;
        try {
            due = providers.takeDue(batchSize, interval);
        } catch (DataAccessException e) {
            log.warn("Rating refresh skipped, the Rating DB did not answer: {}", e.getClass().getSimpleName());
            return;
        }
        if (due.isEmpty()) {
            return;
        }
        List<CompletableFuture<RatingStatsResult>> asked = due.stream().map(this::ask).toList();
        try {
            CompletableFuture.allOf(asked.toArray(CompletableFuture[]::new)).get(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | ExecutionException e) {
            // Late answers are still stored and published when they come; this turn only stops waiting.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        int failed = 0;
        for (int i = 0; i < due.size(); i++) {
            if (!(asked.get(i).getNow(null) instanceof RatingStatsResult.Found)) {
                failed++;
                retrySoon(due.get(i));
            }
        }
        log.info("Rating refresh asked CP for {} providers, {} without an answer yet", due.size(), failed);
    }

    private void retrySoon(UUID providerId) {
        try {
            providers.retrySoon(providerId, retryAfter);
        } catch (DataAccessException e) {
            // The provider keeps its normal turn.
        }
    }

    private CompletableFuture<RatingStatsResult> ask(UUID providerId) {
        try {
            return ratings.fetch(providerId).exceptionally(failure -> null);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
