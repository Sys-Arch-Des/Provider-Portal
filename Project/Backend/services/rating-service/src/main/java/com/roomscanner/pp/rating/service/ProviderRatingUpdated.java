package com.roomscanner.pp.rating.service;

import com.roomscanner.pp.rating.cp.RatingStatistics;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Payload of a {@code provider.rating.updated} event on pp.rating.events (M2-64): a provider's overall average and
 * number of reviews, as CP answered them. Search keeps them in {@code search_provider_rating}.
 *
 * <ul>
 *   <li>{@code overallRating} is null when the provider has no reviews, never 0.</li>
 *   <li>{@code refreshedAt} is when PP asked CP. Search keeps only the newest, so a repeated or older event changes
 *       nothing.</li>
 * </ul>
 */
record ProviderRatingUpdated(UUID providerId, BigDecimal overallRating, int ratingCount, Instant refreshedAt) {

    static final String TYPE = "provider.rating.updated";

    static ProviderRatingUpdated of(UUID providerId, RatingStatistics statistics, Instant askedAt) {
        int count = statistics.overall().count() == null ? 0 : statistics.overall().count();
        BigDecimal average = count == 0 ? null : statistics.overall().average();
        return new ProviderRatingUpdated(providerId, average, count, askedAt);
    }
}
