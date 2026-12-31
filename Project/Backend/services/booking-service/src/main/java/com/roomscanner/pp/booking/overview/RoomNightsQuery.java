package com.roomscanner.pp.booking.overview;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.roomscanner.pp.booking.overview.ProviderBookingViews.BranchNights;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.Night;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.RoomNights;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Which of the next nights are taken, for "Next 14 nights" on the Rooms page (#346). It counts bookings, not the
 * inventory's reserved units, because those do not tell a new request from a confirmed booking. A quote that nobody has
 * paid yet is neither.
 */
@Service
class RoomNightsQuery {

    /** As many as the Rooms page shows. */
    static final int NIGHTS = 14;

    private final BookingDatabases databases;
    private final ShardRouter router;
    private final Clock clock;

    @Autowired
    RoomNightsQuery(BookingDatabases databases, ShardRouter router) {
        this(databases, router, Clock.systemUTC());
    }

    RoomNightsQuery(BookingDatabases databases, ShardRouter router, Clock clock) {
        this.databases = databases;
        this.router = router;
        this.clock = clock;
    }

    /**
     * The first night is today at the property. The answer is empty for a branch without rooms, for one that Booking does
     * not know yet, and for another provider's. A new room is missing until its event arrives.
     */
    BranchNights next(UUID providerId, UUID branchId) {
        return router.shardForBranch(branchId)
                .map(shard -> databases.shard(shard).query("""
                        SELECT r.room_id, n.night,
                               coalesce(sum(b.quantity) FILTER (WHERE b.status = 'APPROVED'), 0) AS booked,
                               coalesce(sum(b.quantity) FILTER (WHERE b.status = 'PENDING'), 0) AS new_requests
                        FROM room_snapshot r
                        CROSS JOIN LATERAL (
                            SELECT CAST(CAST(? AS timestamptz) AT TIME ZONE r.timezone AS date) + i AS night
                            FROM generate_series(0, ? - 1) AS i) n
                        LEFT JOIN booking b ON b.branch_id = r.branch_id AND b.room_id = r.room_id
                             AND b.status IN ('PENDING', 'APPROVED') AND b.check_in <= n.night AND b.check_out > n.night
                        WHERE r.branch_id = ? AND r.provider_id = ? AND r.status = 'ACTIVE'
                        GROUP BY r.room_id, n.night
                        ORDER BY r.room_id, n.night
                        """, rows -> {
                    String from = null;
                    List<RoomNights> rooms = new ArrayList<>();
                    while (rows.next()) {
                        UUID room = rows.getObject("room_id", UUID.class);
                        if (rooms.isEmpty() || !rooms.getLast().roomId().equals(room)) {
                            rooms.add(new RoomNights(room, new ArrayList<>(NIGHTS)));
                        }
                        if (from == null) {
                            from = rows.getString("night"); // a branch has one time zone, so all its rooms start here
                        }
                        rooms.getLast().nights().add(new Night(rows.getInt("booked"), rows.getInt("new_requests")));
                    }
                    return new BranchNights(from, rooms);
                }, Timestamp.from(clock.instant()), NIGHTS, branchId, providerId))
                .orElseGet(() -> new BranchNights(null, List.of()));
    }
}
