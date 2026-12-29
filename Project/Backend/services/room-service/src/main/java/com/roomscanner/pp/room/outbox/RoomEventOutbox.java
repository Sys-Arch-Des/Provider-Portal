package com.roomscanner.pp.room.outbox;

import com.roomscanner.pp.messaging.Topics;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.room.branch.Branch;
import com.roomscanner.pp.room.branch.ServiceCity;
import com.roomscanner.pp.room.listing.Room;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Saves branch and room events in the outbox of the shard the change is on, through {@code pp-messaging}.
 * Call it inside the transaction that makes the change; the writer refuses a call outside one.
 */
@Component
public class RoomEventOutbox {

    private final OutboxWriter writer;

    RoomEventOutbox(OutboxWriter writer) {
        this.writer = writer;
    }

    public void branchUpserted(Branch branch, ServiceCity city) {
        writer.enqueueEvent(Topics.ROOM_EVENTS, branch.getBranchId().toString(), BranchUpserted.TYPE,
                BranchUpserted.of(branch, city));
    }

    public void roomUpserted(Room room, Branch branch, ServiceCity city) {
        writer.enqueueEvent(Topics.ROOM_EVENTS, room.getRoomId().toString(), RoomUpserted.TYPE,
                RoomUpserted.of(room, branch, city));
    }

    /** The last event of a room that moved to the archive: the next version, no longer {@code ACTIVE}. */
    public void roomArchived(Room room, Branch branch, ServiceCity city, Instant archivedAt) {
        writer.enqueueEvent(Topics.ROOM_EVENTS, room.getRoomId().toString(), RoomUpserted.TYPE,
                RoomUpserted.of(room, branch, city).archived(archivedAt));
    }
}
