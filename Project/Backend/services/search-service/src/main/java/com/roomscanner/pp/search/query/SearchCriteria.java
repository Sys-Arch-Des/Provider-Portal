package com.roomscanner.pp.search.query;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;

/** The contract's SearchCriteria (§3.1): which rooms, for which nights, and for how many people. */
public record SearchCriteria(ListingQuery listing, Stay stay, int adults, int children, int rooms) {

    /** @throws IllegalArgumentException if the guests or rooms break a rule (maps to VALIDATION_ERROR) */
    public SearchCriteria {
        Objects.requireNonNull(listing, "listing");
        Objects.requireNonNull(stay, "stay");
        if (adults < 1 || children < 0 || rooms < 1 || rooms > (long) adults + children) {
            throw new IllegalArgumentException(
                    "adults must be at least 1, children at least 0, and rooms from 1 to the number of guests");
        }
    }

    long guests() {
        return (long) adults + children;
    }

    /** The same for the same search on every instance, so a cursor can be tied to its search. */
    String fingerprint() {
        String text = List.of(listing.country(), listing.city(), listing.keyword(), new TreeSet<>(listing.roomTypes()),
                new TreeSet<>(listing.categories()), new TreeSet<>(listing.amenities()), stay, adults, children, rooms)
                .toString();
        return UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
