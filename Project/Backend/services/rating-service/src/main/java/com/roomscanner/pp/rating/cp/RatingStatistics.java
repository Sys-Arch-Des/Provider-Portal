package com.roomscanner.pp.rating.cp;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The {@code data} of CP's {@code rating.stats.response} (CP-02), kept exactly as CP sent it.
 *
 * <p>PP never recalculates these figures (PP-RATING-S01): averages, counts and preset percentages are CP's.
 * A metric with no ratings has {@code count: 0} and {@code average: null}; the null is kept, never turned into 0.
 * Numbers are {@link BigDecimal} so CP's precision survives (for example a percentage of 33.3).
 *
 * @param subcategories keyed by metric name ({@code SERVICE}, {@code FRIENDLINESS}, {@code ROOM})
 */
public record RatingStatistics(String providerId, Metric overall, Map<String, Subcategory> subcategories) {

    public RatingStatistics {
        subcategories = subcategories == null ? Map.of() : Map.copyOf(subcategories);
    }

    /** Average (null when there are no ratings) and number of ratings. */
    public record Metric(BigDecimal average, Integer count) {
    }

    /** One subcategory's average and count, plus CP's preset options with their counts and percentages. */
    public record Subcategory(BigDecimal average, Integer count, List<PresetOption> presetOptions) {

        public Subcategory {
            presetOptions = presetOptions == null ? List.of() : List.copyOf(presetOptions);
        }
    }

    /**
     * A preset feedback option. {@code percentage} uses CP's denominator (CP decision D8): PP shows it as sent and
     * never derives it from a page of reviews.
     */
    public record PresetOption(String optionId, String label, String starGroup, Integer count, BigDecimal percentage) {
    }

    /** CP's figures for one subcategory, if CP sent it. */
    public Optional<Subcategory> subcategory(RatingMetric metric) {
        return Optional.ofNullable(subcategories.get(metric.name()));
    }

    /**
     * Why this reply cannot be used for the given request, or empty if it can. The figures themselves are not
     * checked or corrected: only that the reply is about the provider PP asked for and has the shape the contract
     * promises (every requested metric present, counts present and not negative).
     */
    public Optional<String> problemFor(String requestedProviderId, List<RatingMetric> requestedMetrics) {
        if (!requestedProviderId.equals(providerId)) {
            return Optional.of("reply is for provider " + providerId + ", not " + requestedProviderId);
        }
        if (requestedMetrics.contains(RatingMetric.OVERALL) && !validCount(overall)) {
            return Optional.of("overall is missing or has no valid count");
        }
        for (RatingMetric metric : requestedMetrics) {
            if (!metric.isSubcategory()) {
                continue;
            }
            Subcategory figures = subcategories.get(metric.name());
            if (figures == null || figures.count() == null || figures.count() < 0) {
                return Optional.of(metric + " is missing or has no valid count");
            }
            for (PresetOption option : figures.presetOptions()) {
                if (option == null || option.optionId() == null || option.count() == null || option.count() < 0) {
                    return Optional.of(metric + " has a preset option without an ID or a valid count");
                }
            }
        }
        return Optional.empty();
    }

    private static boolean validCount(Metric metric) {
        return metric != null && metric.count() != null && metric.count() >= 0;
    }
}
