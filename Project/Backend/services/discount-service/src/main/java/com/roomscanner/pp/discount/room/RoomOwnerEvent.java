package com.roomscanner.pp.discount.room;

import java.util.Objects;
import java.util.UUID;

/**
 * The part of a {@code room.upserted} payload (Room Service, M2-04) that Discount needs. Other fields are ignored.
 * A missing field is rejected instead of being read as null or 0.
 */
record RoomOwnerEvent(UUID roomId, UUID providerId, Long sourceVersion) {

    static final String TYPE = "room.upserted";

    RoomOwnerEvent {
        Objects.requireNonNull(roomId, "roomId");
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(sourceVersion, "sourceVersion");
    }
}
