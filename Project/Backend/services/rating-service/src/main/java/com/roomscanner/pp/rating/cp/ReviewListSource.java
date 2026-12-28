package com.roomscanner.pp.rating.cp;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Where the Rating API gets a provider's reviews, one CP page at a time (CP-03). {@link ReviewListClient} asks CP over
 * Kafka; tests inject a fake.
 */
public interface ReviewListSource {

    /**
     * One page of the provider's active reviews. The future never completes exceptionally.
     *
     * @param cursor CP's cursor from the previous page, or {@code null} for the first page
     * @param limit  1 to {@value ReviewListClient#MAX_LIMIT}
     * @throws IllegalArgumentException if {@code limit} is out of range
     * @throws IllegalStateException    if the source cannot take requests (the service is shutting down)
     */
    CompletableFuture<ReviewListResult> fetch(UUID providerId, String cursor, int limit);
}
