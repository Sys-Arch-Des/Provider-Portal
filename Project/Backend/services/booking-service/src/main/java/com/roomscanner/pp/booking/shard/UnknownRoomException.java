package com.roomscanner.pp.booking.shard;

import java.util.UUID;

/** PP-08 named a room that Booking has never received from pp.room.events (maps to ROOM_NOT_FOUND). */
public class UnknownRoomException extends RuntimeException {

    public UnknownRoomException(UUID roomId) {
        super("Room " + roomId + " is not in the booking directory; no pp.room.events seen for it");
    }
}
