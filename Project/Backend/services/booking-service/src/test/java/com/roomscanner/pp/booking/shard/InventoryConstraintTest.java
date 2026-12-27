package com.roomscanner.pp.booking.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** room_inventory_day must never allow held + reserved above total, or negative counts (PP-BOOK-S02). */
class InventoryConstraintTest extends BookingDatabasesTestSupport {

    private static final LocalDate NIGHT = LocalDate.of(2027, 1, 18);

    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private UUID room;

    @BeforeEach
    void roomWithTwoUnits() {
        emptyAllTables();
        room = UUID.randomUUID();
        shard.update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable, quantity,
                    capacity, price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Deluxe Double', 'ACTIVE', true, 2, 2, 1200000, 'VND', 'Asia/Ho_Chi_Minh', 1)
                """, room, UUID.randomUUID(), UUID.randomUUID());
        shard.update("""
                INSERT INTO room_inventory_day (room_id, stay_date, branch_id, total_quantity)
                SELECT room_id, ?, branch_id, quantity FROM room_snapshot WHERE room_id = ?
                """, NIGHT, room);
    }

    @Test
    void holdingAndReservingUpToTheTotalIsAllowed() {
        setCounts(1, 1);

        assertThat(shard.queryForObject(
                "SELECT held_quantity + reserved_quantity FROM room_inventory_day WHERE room_id = ?",
                Integer.class, room)).isEqualTo(2);
    }

    @Test
    void overbookingIsRejected() {
        assertThatThrownBy(() -> setCounts(2, 1))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("room_inventory_day_no_overbooking");
    }

    @Test
    void negativeCountsAreRejected() {
        assertThatThrownBy(() -> setCounts(-1, 0)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> setCounts(0, -1)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theHoldUpdateFindsNoRowWhenANightIsFull() {
        setCounts(1, 1);

        int held = shard.update("""
                UPDATE room_inventory_day SET held_quantity = held_quantity + ?
                WHERE room_id = ? AND stay_date = ? AND held_quantity + reserved_quantity + ? <= total_quantity
                """, 1, room, NIGHT, 1);

        assertThat(held).isZero();
    }

    private void setCounts(int held, int reserved) {
        shard.update("UPDATE room_inventory_day SET held_quantity = ?, reserved_quantity = ? WHERE room_id = ?",
                held, reserved, room);
    }
}
