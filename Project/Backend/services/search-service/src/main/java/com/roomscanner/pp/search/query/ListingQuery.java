package com.roomscanner.pp.search.query;

import java.util.Objects;
import java.util.Set;

/**
 * The part of the contract's SearchCriteria (§3.1) that is about the room itself. An empty filter group matches every
 * room, and so does a blank keyword.
 */
public record ListingQuery(String country, String city, String keyword, Set<RoomType> roomTypes,
        Set<ProviderCategory> categories, Set<Amenity> amenities) {

    /** As long as the longest property name. A keyword of many thousand words would only keep the database busy. */
    static final int MAX_KEYWORD_LENGTH = 200;

    /** @throws IllegalArgumentException if the keyword cannot be searched (maps to VALIDATION_ERROR) */
    public ListingQuery {
        Objects.requireNonNull(city, "city");
        keyword = keyword == null ? "" : keyword.strip();
        if (keyword.length() > MAX_KEYWORD_LENGTH || keyword.indexOf('\0') >= 0) { // PostgreSQL text has no NUL
            throw new IllegalArgumentException("The keyword is longer than " + MAX_KEYWORD_LENGTH
                    + " characters or has a NUL character");
        }
        roomTypes = Set.copyOf(roomTypes);
        categories = Set.copyOf(categories);
        amenities = Set.copyOf(amenities);
    }
}
