package com.roomscanner.pp.booking.room;

/** Internal interface (C4 "Booking Service — reservations"): keeps Booking's local copy of 2.4 rooms current. */
public interface RoomSnapshotApi {

    void apply(RoomUpserted room);
}
