package com.roomscanner.pp.booking.room;

import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Applies room events to the Booking Directory DB (branch_shard_map, room_locator) and to the room's shard
 * (room_snapshot), so Booking keeps working when the Room Service is down.
 * An event whose sourceVersion is not newer than the stored one changes nothing, so redelivery is safe.
 */
public class RoomSnapshotProjector implements RoomSnapshotApi {

    private static final Logger log = LoggerFactory.getLogger(RoomSnapshotProjector.class);

    private final BookingDatabases databases;
    private final ShardRouter router;

    public RoomSnapshotProjector(BookingDatabases databases, ShardRouter router) {
        this.databases = databases;
        this.router = router;
    }

    @Override
    public void apply(RoomUpserted room) {
        if (movesToAnotherBranch(room)) {
            log.warn("Ignored room {} version {}: it is stored under branch {} and a room never changes branch",
                    room.roomId(), room.sourceVersion(), storedBranch(room));
            return;
        }
        ShardId shard = router.assignShard(room.branchId());
        int locatorRows = upsertLocator(room);
        int snapshotRows = upsertSnapshot(shard, room);
        if (locatorRows + snapshotRows == 0) {
            log.debug("Skipped room {} version {}: not newer than stored", room.roomId(), room.sourceVersion());
        }
    }

    private boolean movesToAnotherBranch(RoomUpserted room) {
        UUID stored = storedBranch(room);
        return stored != null && !stored.equals(room.branchId());
    }

    private UUID storedBranch(RoomUpserted room) {
        return databases.directory()
                .queryForList("SELECT branch_id FROM room_locator WHERE room_id = ?", UUID.class, room.roomId())
                .stream().findFirst().orElse(null);
    }

    private int upsertLocator(RoomUpserted room) {
        return databases.directory().update("""
                INSERT INTO room_locator (room_id, branch_id, source_version) VALUES (?, ?, ?)
                ON CONFLICT (room_id) DO UPDATE
                SET branch_id = excluded.branch_id, source_version = excluded.source_version, updated_at = now()
                WHERE room_locator.source_version < excluded.source_version
                """, room.roomId(), room.branchId(), version(room));
    }

    private int upsertSnapshot(ShardId shard, RoomUpserted room) {
        return databases.shard(shard).update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable,
                    available_from, available_until, quantity, capacity, price_amount, currency, timezone,
                    source_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (room_id) DO UPDATE
                SET provider_id = excluded.provider_id, branch_id = excluded.branch_id, name = excluded.name,
                    status = excluded.status, bookable = excluded.bookable,
                    available_from = excluded.available_from, available_until = excluded.available_until,
                    quantity = excluded.quantity, capacity = excluded.capacity,
                    price_amount = excluded.price_amount, currency = excluded.currency,
                    timezone = excluded.timezone, source_version = excluded.source_version, updated_at = now()
                WHERE room_snapshot.source_version < excluded.source_version
                """,
                room.roomId(), room.providerId(), room.branchId(), room.name(), room.status(), room.bookable(),
                room.availableFrom(), room.availableUntil(), room.quantity(), room.capacity(),
                room.pricePerNight().amount(), room.pricePerNight().currency(), room.timezone(), version(room));
    }

    // The tables keep the version as an int; the Room Service counts from 1, so this fails only after 2 billion edits.
    private static int version(RoomUpserted room) {
        return Math.toIntExact(room.sourceVersion());
    }
}
