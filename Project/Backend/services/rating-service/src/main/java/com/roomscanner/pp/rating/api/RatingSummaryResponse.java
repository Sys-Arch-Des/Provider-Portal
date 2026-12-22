package com.roomscanner.pp.rating.api;

import com.roomscanner.pp.rating.cp.RatingMetric;
import com.roomscanner.pp.rating.cp.RatingStatistics;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Body of {@code GET /api/v1/ratings/summary}: CP's CP-02 figures, unchanged (PP-RATING-S01).
 *
 * <p>Same shape as CP's reply, so the frontend can use the contract's example as a fixture. {@code subcategories} has
 * Service, Friendliness and Room in that order. A provider with no ratings has {@code count: 0} and
 * {@code average: null}, never 0. Preset percentages are CP's (D8), never worked out by PP.
 */
public record RatingSummaryResponse(String providerId, RatingStatistics.Metric overall,
                                    Map<String, RatingStatistics.Subcategory> subcategories) {

    static RatingSummaryResponse from(RatingStatistics statistics) {
        Map<String, RatingStatistics.Subcategory> topics = new LinkedHashMap<>();
        for (RatingMetric metric : RatingMetric.values()) {
            if (metric.isSubcategory()) {
                statistics.subcategory(metric).ifPresent(figures -> topics.put(metric.name(), figures));
            }
        }
        return new RatingSummaryResponse(statistics.providerId(), statistics.overall(), topics);
    }
}
