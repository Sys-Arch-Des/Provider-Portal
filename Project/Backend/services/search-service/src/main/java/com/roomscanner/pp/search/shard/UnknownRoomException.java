package com.roomscanner.pp.search.shard;

import java.util.UUID;

/** The directory does not know the room (maps to HTTP 404). */
public class UnknownRoomException extends RuntimeException {

    public UnknownRoomException(UUID roomId) {
        super("Search has no room " + roomId);
    }
}
