package com.roomscanner.pp.room.archive;

import com.roomscanner.pp.room.listing.RoomView;
import java.time.Instant;

/**
 * One archived room, read-only (PP-ROOM-S04: an archived room can be viewed, not changed or restored).
 *
 * @param room       the room as it was when it was archived ({@code room_archive.snapshot})
 * @param archivedAt when it was archived
 * @param reason     why, as given when it was archived
 */
public record ArchivedRoomDetail(RoomView room, Instant archivedAt, String reason) {
}
