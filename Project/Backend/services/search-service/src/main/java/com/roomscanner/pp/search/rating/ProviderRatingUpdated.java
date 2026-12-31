package com.roomscanner.pp.search.rating;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of a {@code provider.rating.updated} event on pp.rating.events (published by the Rating Service, M2-64): the
 * provider's overall average and number of reviews from CP, and when PP asked CP for them.
 *
 * <p>A provider without reviews has no rating, never 0 stars: with a count of 0 the rating is always null. A rating
 * outside 0 to 5, a negative count, or a count without a rating is refused, so the event is dropped.
 */
record ProviderRatingUpdated(UUID providerId, BigDecimal overallRating, Integer ratingCount, Instant refreshedAt) {

    static final String TYPE = "provider.rating.updated";

    private static final BigDecimal FIVE = BigDecimal.valueOf(5);

    ProviderRatingUpdated {
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(ratingCount, "ratingCount");
        Objects.requireNonNull(refreshedAt, "refreshedAt");
        if (ratingCount < 0) {
            throw new IllegalArgumentException("ratingCount must not be negative");
        }
        if (ratingCount == 0) {
            overallRating = null;
        } else if (overallRating == null || overallRating.signum() < 0 || overallRating.compareTo(FIVE) > 0) {
            throw new IllegalArgumentException("overallRating must be between 0 and 5 when there are reviews");
        }
    }
}
