package com.roomscanner.pp.discount.room;

/** A room event that failed because the database is temporarily unavailable; RoomEventErrorHandling retries it. */
final class RoomEventOutage extends RuntimeException {

    RoomEventOutage(Throwable cause) {
        super("Database temporarily unavailable while applying a room event", cause);
    }
}
