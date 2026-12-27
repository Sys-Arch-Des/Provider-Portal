package com.roomscanner.pp.search.query;

import java.util.List;

/** The PP-02 result. */
public record ProviderRooms(ProviderSummary provider, List<RoomListing> rooms) {
}
