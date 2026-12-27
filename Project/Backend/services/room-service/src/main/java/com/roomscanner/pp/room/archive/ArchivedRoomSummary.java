package com.roomscanner.pp.room.archive;

import com.roomscanner.pp.room.listing.Money;
import com.roomscanner.pp.room.listing.RoomType;
import java.time.Instant;
import java.util.UUID;

/** One row of a property's archived rooms, from the columns of {@code room_archive}. */
public record ArchivedRoomSummary(
        UUID roomId,
        UUID branchId,
        String name,
        RoomType roomType,
        Money pricePerNight,
        Instant archivedAt) {
}
