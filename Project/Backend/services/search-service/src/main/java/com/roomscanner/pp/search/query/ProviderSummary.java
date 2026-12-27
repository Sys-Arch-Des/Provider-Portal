package com.roomscanner.pp.search.query;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A provider in a search result (PP-01, PP-02). Room types, services, free rooms and price are those of its rooms that
 * match the search.
 *
 * @param availableQuantity the most free rooms of one listing: PP does not mix listings for one party
 */
public record ProviderSummary(UUID providerId, String name, String logoUrl, String city, String country,
        String category, List<String> roomTypes, List<String> amenities, int availableQuantity,
        Money minPricePerNight, BigDecimal overallRating, int ratingCount) {
}
