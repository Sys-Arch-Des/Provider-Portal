package com.roomscanner.pp.booking.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.inventory.InventoryService.Night;
import com.roomscanner.pp.booking.room.RoomSnapshotProjector;
import com.roomscanner.pp.booking.room.RoomUpserted;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.booking.shard.UnknownRoomException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

class NightlyAvailabilityTest extends BookingDatabasesTestSupport {
    private static final LocalDate ARRIVAL = LocalDate.of(2027, 3, 13);
    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final ShardRouter router = new ShardRouter(DATABASES_UNDER_TEST);
    private final RoomSnapshotProjector projector = new RoomSnapshotProjector(DATABASES_UNDER_TEST, router);
    private final InventoryService availability =
            new InventoryService(new InventoryRepository(DATABASES_UNDER_TEST, router));
    private final JdbcTemplate shard = DATABASES_UNDER_TEST.shard(SHARD_2);

    @BeforeEach
    void projectRoomOnSecondShard() {
        emptyAllTables();
        router.assignShard(UUID.randomUUID());
        projector.apply(new RoomUpserted(room, UUID.randomUUID(), branch, "Double", "ACTIVE", true,
                null, null, 5, 2, new RoomUpserted.Money(12000L, "USD"), "America/New_York", 1L));
        assertThat(router.shardForRoom(room)).isEqualTo(SHARD_2);
    }

    @Test
    void readsEveryNightInOrderIncludingSoldOutAndUntouchedNightsButNotCheckout() {
        inventory(3, 5, 5, 0);
        inventory(2, 5, 2, 3);
        inventory(0, 5, 1, 2);

        assertThat(availability.forStay(room, ARRIVAL, ARRIVAL.plusDays(3))).containsExactly(
                new Night(ARRIVAL, 2), new Night(ARRIVAL.plusDays(1), 5), new Night(ARRIVAL.plusDays(2), 0));
        assertThat(shard.queryForObject("SELECT count(*) FROM room_inventory_day", Integer.class)).isEqualTo(3);
    }

    @Test
    void respectsNightlyLimitsAndClampsAfterAQuantityReduction() {
        inventory(0, 2, 1, 0);
        inventory(1, 5, 2, 2);
        shard.update("UPDATE room_snapshot SET quantity = 3 WHERE room_id = ?", room);

        assertThat(availability.forStay(room, ARRIVAL, ARRIVAL.plusDays(2)))
                .extracting(Night::availableQuantity).containsExactly(1, 0);
    }

    @Test
    void onlyTheInclusiveSaleWindowIsBookable() {
        shard.update("UPDATE room_snapshot SET available_from = ?, available_until = ? WHERE room_id = ?",
                ARRIVAL, ARRIVAL, room);
        assertThat(availability.forStay(room, ARRIVAL.minusDays(1), ARRIVAL.plusDays(2)))
                .extracting(Night::availableQuantity).containsExactly(0, 5, 0);
    }

    @Test
    void closedAndArchivedRoomsHaveNoFreeUnits() {
        shard.update("UPDATE room_snapshot SET bookable = false WHERE room_id = ?", room);
        assertThat(availability.forStay(room, ARRIVAL, ARRIVAL.plusDays(1))).containsExactly(new Night(ARRIVAL, 0));
        shard.update("UPDATE room_snapshot SET bookable = true, status = 'ARCHIVED' WHERE room_id = ?", room);
        assertThat(availability.forStay(room, ARRIVAL, ARRIVAL.plusDays(1))).containsExactly(new Night(ARRIVAL, 0));
    }

    @Test
    void unknownRoomIsNotSoldOut() {
        assertThatThrownBy(() -> availability.forStay(UUID.randomUUID(), ARRIVAL, ARRIVAL.plusDays(1)))
                .isInstanceOf(UnknownRoomException.class);
    }

    @Test
    void missingOrOlderSnapshotIsRetryable() {
        DATABASES_UNDER_TEST.directory().update("UPDATE room_locator SET source_version = 2 WHERE room_id = ?", room);
        assertThatThrownBy(() -> availability.forStay(room, ARRIVAL, ARRIVAL.plusDays(1)))
                .isInstanceOf(TransientDataAccessException.class);
        shard.update("DELETE FROM room_snapshot WHERE room_id = ?", room);
        assertThatThrownBy(() -> availability.forStay(room, ARRIVAL, ARRIVAL.plusDays(1)))
                .isInstanceOf(TransientDataAccessException.class);
    }

    @Test
    void rejectsEmptyOrReversedStays() {
        assertThatThrownBy(() -> availability.forStay(room, ARRIVAL, ARRIVAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> availability.forStay(room, ARRIVAL, ARRIVAL.minusDays(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLongStayCanReadJustTheFirstNightWithoutExpandingTheWholeRange() {
        var first = availability.forStay(room, ARRIVAL, LocalDate.of(9999, 12, 31)).findFirst();
        assertThat(first).contains(new Night(ARRIVAL, 5));
    }

    @Test
    void excludesOtherRoomsOnTheSameShard() {
        UUID other = UUID.randomUUID();
        projector.apply(new RoomUpserted(other, UUID.randomUUID(), branch, "Twin", "ACTIVE", true,
                null, null, 2, 2, new RoomUpserted.Money(8000L, "USD"), "America/New_York", 1L));
        inventory(0, 5, 5, 0);
        assertThat(availability.forStay(other, ARRIVAL, ARRIVAL.plusDays(1)))
                .containsExactly(new Night(ARRIVAL, 2));
    }

    @Test
    void acceptsVersionsAboveTheIntegerRangeAndAnOpenEndedWindow() {
        long version = (long) Integer.MAX_VALUE + 1;
        projector.apply(new RoomUpserted(room, UUID.randomUUID(), branch, "Double", "ACTIVE", true,
                ARRIVAL, null, 4, 2, new RoomUpserted.Money(12000L, "USD"), "America/New_York", version));
        assertThat(router.routeForRoom(room).sourceVersion()).isEqualTo(version);
        assertThat(availability.forStay(room, ARRIVAL.minusDays(1), ARRIVAL.plusDays(2)))
                .extracting(Night::availableQuantity).containsExactly(0, 4, 4);
    }

    private void inventory(int offset, int total, int held, int reserved) {
        shard.update("""
                INSERT INTO room_inventory_day
                    (room_id, stay_date, branch_id, total_quantity, held_quantity, reserved_quantity)
                VALUES (?, ?, ?, ?, ?, ?)
                """, room, ARRIVAL.plusDays(offset), branch, total, held, reserved);
    }
}
