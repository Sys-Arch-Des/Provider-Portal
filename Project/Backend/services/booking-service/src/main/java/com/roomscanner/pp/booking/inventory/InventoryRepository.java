package com.roomscanner.pp.booking.inventory;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.stereotype.Repository;

@Repository
class InventoryRepository {

    record Day(int total, int held, int reserved) {}

    record Snapshot(boolean open, LocalDate from, LocalDate until, int quantity, Map<LocalDate, Day> days) {}

    private final BookingDatabases databases;
    private final ShardRouter router;

    InventoryRepository(BookingDatabases databases, ShardRouter router) {
        this.databases = databases;
        this.router = router;
    }

    Snapshot load(UUID roomId, LocalDate checkIn, LocalDate checkOut) {
        var route = router.routeForRoom(roomId);
        // Keep the snapshot even when none of the requested nights has a counter yet.
        return databases.shard(route.shard()).query("""
                SELECT r.status = 'ACTIVE' AND r.bookable AS open_for_sale,
                       r.available_from, r.available_until, r.quantity,
                       d.stay_date, d.total_quantity, d.held_quantity, d.reserved_quantity
                FROM room_snapshot r
                LEFT JOIN room_inventory_day d ON d.room_id = r.room_id
                     AND d.stay_date >= ? AND d.stay_date < ?
                WHERE r.room_id = ? AND r.source_version >= ?
                """, rows -> {
            // Directory writes precede snapshot writes. Do not report a projection gap as sold out.
            if (!rows.next()) {
                throw new TransientDataAccessResourceException("Booking snapshot has not caught up for " + roomId);
            }
            boolean open = rows.getBoolean("open_for_sale");
            LocalDate from = rows.getObject("available_from", LocalDate.class);
            LocalDate until = rows.getObject("available_until", LocalDate.class);
            int quantity = rows.getInt("quantity");
            Map<LocalDate, Day> days = new HashMap<>();
            do {
                LocalDate date = rows.getObject("stay_date", LocalDate.class);
                if (date != null) {
                    days.put(date, new Day(rows.getInt("total_quantity"), rows.getInt("held_quantity"),
                            rows.getInt("reserved_quantity")));
                }
            } while (rows.next());
            return new Snapshot(open, from, until, quantity, days);
        }, checkIn, checkOut, roomId, route.sourceVersion());
    }
}
