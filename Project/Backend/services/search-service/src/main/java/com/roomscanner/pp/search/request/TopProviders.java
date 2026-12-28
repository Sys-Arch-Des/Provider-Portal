package com.roomscanner.pp.search.request;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.roomscanner.pp.search.query.Money;
import com.roomscanner.pp.search.query.ProviderSummary;

/** The best providers of a city, the best one first. Empty if none has a free room. */
record TopProviders(List<EventProvider> providers) {

    /**
     * The contract's EventProvider (§5).
     *
     * @param pricePerNight the provider's cheapest free room
     * @param overallRating null: not rated yet
     */
    record EventProvider(UUID providerId, String name, String category, String logoUrl, Money pricePerNight,
            BigDecimal overallRating) {
    }

    static TopProviders of(List<ProviderSummary> found) {
        return new TopProviders(found.stream().map(provider -> new EventProvider(provider.providerId(), provider.name(),
                provider.category(), provider.logoUrl(), provider.minPricePerNight(), provider.overallRating())).toList());
    }
}
