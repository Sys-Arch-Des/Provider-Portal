package com.roomscanner.pp.search.query;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * One room for our own Guest view: the PP-03 fields, and the property's name and rating next to them.
 *
 * @param providerName  null until the provider's profile is known
 * @param overallRating null until the first review
 */
public record GuestRoom(@JsonUnwrapped RoomDetail room, String providerName, BigDecimal overallRating,
        int ratingCount) {
}
