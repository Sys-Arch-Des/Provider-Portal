package com.roomscanner.pp.search.request;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.roomscanner.pp.search.query.Amenity;
import com.roomscanner.pp.search.query.ListingQuery;
import com.roomscanner.pp.search.query.ProviderCategory;
import com.roomscanner.pp.search.query.RoomType;
import com.roomscanner.pp.search.query.SearchCriteria;
import com.roomscanner.pp.search.query.Stay;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;

/**
 * The contract's SearchCriteria (§3.1) as CP sends it, or as the query parameters of our web app. PP-01 adds
 * {@code cursor} and {@code limit} next to it.
 */
record SearchPayload(String country, String city, @DateTimeFormat(iso = ISO.DATE) LocalDate checkIn,
        @DateTimeFormat(iso = ISO.DATE) LocalDate checkOut, Integer adults, Integer children, Integer rooms, String q, List<RoomType> roomTypes, List<ProviderCategory> categories,
        List<Amenity> amenities, String cursor, Integer limit) {

    private static final int DEFAULT_LIMIT = 10;

    /** @throws IllegalArgumentException if a rule of §3.1 is broken (maps to VALIDATION_ERROR) */
    SearchCriteria toCriteria() {
        if (isBlank(country) || isBlank(city) || city.indexOf('\0') >= 0 || adults == null) {
            throw new IllegalArgumentException("country, city and adults are required");
        }
        // CP sends what the customer typed. Our codes are "VN" and "hcmc".
        var listing = new ListingQuery(country.toUpperCase(Locale.ROOT), city.strip().toLowerCase(Locale.ROOT), q,
                values(roomTypes), values(categories), values(amenities));
        return new SearchCriteria(listing, new Stay(checkIn, checkOut), adults, children == null ? 0 : children,
                rooms == null ? 1 : rooms);
    }

    int pageSize() {
        return limit == null ? DEFAULT_LIMIT : limit;
    }

    /** CP treats our IDs as opaque text. One that is not a UUID is no ID of ours, so it becomes one nobody has. */
    static UUID id(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notOurs) {
            return new UUID(0, 0);
        }
    }

    private static <T> Set<T> values(List<T> filter) {
        if (filter == null) {
            return Set.of();
        }
        if (filter.stream().anyMatch(value -> value == null)) {
            throw new IllegalArgumentException("A filter has an empty value");
        }
        return Set.copyOf(filter);
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
