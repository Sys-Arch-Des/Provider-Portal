package com.roomscanner.pp.rating.cp;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Where the Rating API gets a provider's CP-02 statistics. {@link RatingStatsClient} asks CP over Kafka; tests inject a
 * fake, and M2-38c can put its cache in front without changing the API.
 */
public interface RatingStatsSource {

    /**
     * The provider's statistics, or why there are none. The future never completes exceptionally.
     *
     * @throws IllegalStateException if the source cannot take requests (the service is shutting down)
     */
    CompletableFuture<RatingStatsResult> fetch(UUID providerId);
}
