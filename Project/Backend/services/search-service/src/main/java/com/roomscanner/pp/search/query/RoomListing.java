package com.roomscanner.pp.search.query;

import java.util.List;
import java.util.UUID;

/** A room in a provider's list (PP-02). {@code availableQuantity} is the smallest number of free rooms on any night. */
public record RoomListing(UUID roomId, UUID branchId, String name, String roomType, int capacity,
        int availableQuantity, Money pricePerNight, List<String> images, List<String> amenities) {
}
