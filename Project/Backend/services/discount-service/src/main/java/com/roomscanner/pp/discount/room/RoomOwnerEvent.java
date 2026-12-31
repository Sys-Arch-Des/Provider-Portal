package com.roomscanner.pp.discount.room;

import java.util.Objects;
import java.util.UUID;

/**
 * The part of a {@code room.upserted} payload (Room Service, M2-04) that Discount needs. Other fields are ignored.
 * A missing field is rejected instead of being read as null or 0.
 *
 * @param status {@code ACTIVE} for a live room; any other value means the room is archived (#201), as for Search
 */
record RoomOwnerEvent(UUID roomId, UUID providerId, Long sourceVersion, String status) {

    static final String TYPE = "room.upserted";
    static final String ACTIVE = "ACTIVE";

    RoomOwnerEvent {
        Objects.requireNonNull(roomId, "roomId");
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(sourceVersion, "sourceVersion");
        Objects.requireNonNull(status, "status");
    }

    boolean active() {
        return ACTIVE.equals(status);
    }
}
