package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class HoldInventoryTest extends BookingDatabasesTestSupport {
    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_1);
    private final TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final LocalDate arrival = LocalDate.of(2027, 1, 10);

    @BeforeEach
    void seed() {
        emptyAllTables();
        shard.update("""
                INSERT INTO room_snapshot (room_id, branch_id, provider_id, name, status, bookable, available_from,
                    available_until, quantity, capacity, price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Double', 'ACTIVE', true, ?, ?, 4, 2, 12000, 'USD', 'UTC', 1)
                """, room, branch, UUID.randomUUID(), arrival, arrival.plusDays(2));
    }

    private void reserve() {
        HoldInventory.reserve(shard, branch, room, arrival, arrival.plusDays(3), 2);
    }

    private void seedNight(int offset, int total, int held, int reserved) {
        shard.update("""
                INSERT INTO room_inventory_day
                    (room_id, branch_id, stay_date, total_quantity, held_quantity, reserved_quantity)
                VALUES (?, ?, ?, ?, ?, ?)
                """, room, branch, arrival.plusDays(offset), total, held, reserved);
    }

    @Test
    void holdsExactlyTheStayAndPreservesExistingCounters() {
        seedNight(1, 4, 1, 1);
        tx.executeWithoutResult(status -> reserve());
        assertThat(shard.queryForList("SELECT stay_date FROM room_inventory_day ORDER BY stay_date", LocalDate.class))
                .containsExactly(arrival, arrival.plusDays(1), arrival.plusDays(2));
        assertThat(shard.queryForList("SELECT held_quantity FROM room_inventory_day ORDER BY stay_date", Integer.class))
                .containsExactly(2, 3, 2);
        assertThat(shard.queryForObject("SELECT sum(reserved_quantity) FROM room_inventory_day", Integer.class)).isOne();
    }

    @Test
    void shortageRollsBackEarlierUpdatesAndNewNights() {
        seedNight(0, 4, 1, 0);
        seedNight(2, 3, 1, 1);
        var before = shard.queryForList("SELECT * FROM room_inventory_day ORDER BY stay_date");
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> reserve()))
                .isInstanceOf(HoldInventory.RoomNotAvailable.class);
        assertThat(shard.queryForList("SELECT * FROM room_inventory_day ORDER BY stay_date")).isEqualTo(before);
    }

    @Test
    void lowerSnapshotQuantityCapsAnOlderCounter() {
        seedNight(1, 8, 1, 2);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> reserve()))
                .isInstanceOf(HoldInventory.RoomNotAvailable.class);
    }

    @Test
    void cannotReserveOutsideTheShardTransaction() {
        assertThatThrownBy(this::reserve).isInstanceOf(IllegalStateException.class);
        assertThat(shard.queryForList("SELECT * FROM room_inventory_day")).isEmpty();
    }
}
