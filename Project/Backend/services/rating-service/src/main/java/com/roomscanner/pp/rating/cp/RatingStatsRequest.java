package com.roomscanner.pp.rating.cp;

import java.util.List;

/**
 * Payload of {@code rating.stats.request} (CP-02).
 *
 * @param platformId this portal's platform code, so CP finds the provider's reviews
 * @param providerId the PP provider whose statistics are asked for
 * @param metrics    the figures to calculate
 */
public record RatingStatsRequest(String platformId, String providerId, List<RatingMetric> metrics) {

    public RatingStatsRequest {
        metrics = List.copyOf(metrics);
    }
}
