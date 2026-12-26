package com.roomscanner.pp.search.query;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

/** The PP-03 result: the fields of the listing itself, and the ones below next to them. */
public record RoomDetail(@JsonUnwrapped RoomListing listing, UUID providerId, String description,
        String branchAddress) {
}
