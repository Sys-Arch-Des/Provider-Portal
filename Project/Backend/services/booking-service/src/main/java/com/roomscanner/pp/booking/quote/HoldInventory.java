package com.roomscanner.pp.booking.quote;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** PP-08 §4.3. The caller must roll back the quote transaction on any failed night. */
final class HoldInventory {

    /** Takes the check-in date, then the last night. Both ends of the sale window are included. */
    static final String OPEN_FOR_STAY = """
            status = 'ACTIVE' AND bookable
                AND (available_from IS NULL OR available_from <= ?)
                AND (available_until IS NULL OR available_until >= ?) AS open_for_stay
            """;

    private HoldInventory() {}

    /** A final answer (contract section 4.3 steps 2 and 4): the quote handler replies with it and nothing is held. */
    static QuoteRejected roomNotAvailable() {
        return new QuoteRejected("ROOM_NOT_AVAILABLE", "Not enough free rooms for every night");
    }

    static void reserve(JdbcTemplate shard, UUID branch, UUID room, LocalDate checkIn, LocalDate checkOut, int quantity) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.hasResource(shard.getDataSource())) {
            throw new IllegalStateException("Inventory requires a transaction on the quote shard");
        }
        if (!checkOut.isAfter(checkIn) || quantity < 1) {
            throw new IllegalArgumentException("Invalid stay or quantity");
        }

        // Keep the projection stable through commit while allowing other quotes to read the same room.
        int supply = shard.query("""
                SELECT quantity,
                """ + OPEN_FOR_STAY + """
                FROM room_snapshot WHERE room_id = ? AND branch_id = ? FOR SHARE
                """, rows -> {
            if (!rows.next()) {
                throw new TransientDataAccessResourceException("Room snapshot missing on the quote shard");
            }
            if (!rows.getBoolean("open_for_stay") || rows.getInt("quantity") < quantity) {
                throw roomNotAvailable();
            }
            return rows.getInt("quantity");
        }, checkIn, checkOut.minusDays(1), room, branch);

        // Each upsert locks its night and checks the latest counters. Acquire overlapping nights in date order.
        // A night follows the room snapshot, so a room whose quantity went up sells the new units at once.
        // The check still counts every existing hold and reservation, so a lower quantity never over-sells.
        int nights = Math.toIntExact(ChronoUnit.DAYS.between(checkIn, checkOut));
        int held = shard.update("""
                INSERT INTO room_inventory_day AS day
                    (room_id, stay_date, branch_id, total_quantity, held_quantity)
                SELECT ?, CAST(? AS date) + n, ?, ?, ?
                FROM generate_series(0, CAST(? AS integer) - 1) AS nights(n)
                ORDER BY n
                ON CONFLICT (room_id, stay_date) DO UPDATE
                SET total_quantity = excluded.total_quantity,
                    held_quantity = day.held_quantity + excluded.held_quantity
                WHERE day.branch_id = excluded.branch_id
                  AND excluded.total_quantity - day.held_quantity - day.reserved_quantity >= excluded.held_quantity
                """, room, checkIn, branch, supply, quantity, nights);
        if (held != nights) {
            throw roomNotAvailable();
        }
    }
}
