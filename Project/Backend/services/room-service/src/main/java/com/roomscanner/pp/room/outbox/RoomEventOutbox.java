package com.roomscanner.pp.room.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.messaging.Topics;
import com.roomscanner.pp.room.branch.Branch;
import com.roomscanner.pp.room.branch.ServiceCity;
import com.roomscanner.pp.room.listing.Room;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Saves branch and room events in the outbox. Call it inside the transaction that makes the change. */
@Component
public class RoomEventOutbox {

    private final OutboxRepository events;
    private final ObjectMapper json;

    RoomEventOutbox(OutboxRepository events, ObjectMapper json) {
        this.events = events;
        this.json = json;
    }

    public void branchUpserted(Branch branch, ServiceCity city) {
        save(branch.getBranchId(), BranchUpserted.TYPE, BranchUpserted.of(branch, city));
    }

    public void roomUpserted(Room room, Branch branch, ServiceCity city) {
        save(room.getRoomId(), RoomUpserted.TYPE, RoomUpserted.of(room, branch, city));
    }

    private void save(UUID aggregateId, String type, Object payload) {
        try {
            events.save(new OutboxEvent(aggregateId, Topics.ROOM_EVENTS, type, json.writeValueAsString(payload),
                    Instant.now()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write " + type + " as JSON", e);
        }
    }
}
