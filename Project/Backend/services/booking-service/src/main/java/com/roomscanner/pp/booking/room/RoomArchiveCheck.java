package com.roomscanner.pp.booking.room;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Says whether the Room Service may archive a room (PP-ROOM-S04), and if so closes the room for new quotes in the same
 * transaction. A quote holds its nights under a shared lock on the room's snapshot, and this check takes that row
 * exclusively. So a quote is either counted here or finds the room closed, and no booking can follow the answer.
 *
 * <p>The room is closed at the version the Room Service asked about, by clearing {@code bookable}. A repeat of that
 * version does not open it again, and the next version does: the Room Service publishes one when it does not archive.
 */
@Component
public class RoomArchiveCheck {

    /**
     * @param closed         the room has no active bookings or holds, and takes no new quotes from now on
     * @param activeBookings pending or approved bookings whose check-out day at the property is not over
     * @param activeHolds    quotes that still hold rooms, so a paid order could turn them into bookings
     */
    public record Result(UUID roomId, long sourceVersion, boolean closed, int activeBookings, int activeHolds) {}

    private record Active(int bookings, int holds) {}

    private final BookingDatabases databases;
    private final ShardRouter router;
    private final Map<ShardId, TransactionTemplate> transactions = new HashMap<>();

    public RoomArchiveCheck(BookingDatabases databases, ShardRouter router) {
        this.databases = databases;
        this.router = router;
        for (ShardId id : databases.shardIds()) {
            var template = new TransactionTemplate(
                    new JdbcTransactionManager(Objects.requireNonNull(databases.shard(id).getDataSource())));
            // The count must see what was committed while this transaction waited for the room.
            template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            transactions.put(id, template);
        }
    }

    /**
     * Safe to repeat.
     *
     * @throws com.roomscanner.pp.booking.shard.UnknownRoomException the room's first event is not here yet
     * @throws org.springframework.dao.DataAccessException           this copy of the room has another version, or a
     *                                                               database is down
     */
    public Result closeIfFree(UUID room, long version) {
        ShardId id = router.shardForRoom(room);
        JdbcTemplate shard = databases.shard(id);
        return transactions.get(id).execute(status -> {
            Long stored = shard.queryForList("SELECT source_version FROM room_snapshot WHERE room_id = ? FOR UPDATE",
                    Long.class, room).stream().findFirst().orElse(null);
            if (stored == null || stored != version) {
                // Behind: a waiting event would open the room again. Ahead: the question is out of date.
                throw new TransientDataAccessResourceException("Room is stored at version " + stored + ", asked for " + version);
            }
            // One statement, so a hold that becomes a booking at this moment is counted once.
            Active active = shard.queryForObject("""
                    SELECT (SELECT count(*) FROM booking
                            WHERE room_id = ? AND status IN ('PENDING', 'APPROVED')
                              AND check_out >= CAST(now() AT TIME ZONE property_timezone AS date)) AS bookings,
                           (SELECT count(*) FROM booking_quote WHERE room_id = ? AND hold_status = 'HELD') AS holds
                    """, (row, i) -> new Active(row.getInt("bookings"), row.getInt("holds")), room, room);
            boolean free = active.bookings() == 0 && active.holds() == 0;
            if (free) {
                shard.update("UPDATE room_snapshot SET bookable = false, updated_at = now() WHERE room_id = ?", room);
            }
            return new Result(room, version, free, active.bookings(), active.holds());
        });
    }
}
