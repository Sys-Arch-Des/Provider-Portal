package com.roomscanner.pp.booking.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ShardRouterTest extends BookingDatabasesTestSupport {

    private final ShardRouter router = new ShardRouter(DATABASES_UNDER_TEST);

    @BeforeEach
    void emptyTables() {
        emptyAllTables();
    }

    @Test
    void newBranchesAreSpreadOverTheShardsAndNeverMove() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        ShardId firstShard = router.assignShard(first);
        ShardId secondShard = router.assignShard(second);

        assertThat(firstShard).isEqualTo(SHARD_1);
        assertThat(secondShard).isEqualTo(SHARD_2);
        assertThat(router.assignShard(first)).isEqualTo(firstShard);
    }

    @Test
    void roomIsRoutedThroughItsBranch() {
        UUID branch = UUID.randomUUID();
        router.assignShard(UUID.randomUUID());
        ShardId branchShard = router.assignShard(branch);
        UUID room = locateRoom(branch);

        assertThat(router.shardForRoom(room)).isEqualTo(branchShard).isEqualTo(SHARD_2);
    }

    @Test
    void unknownRoomGivesAClearError() {
        UUID room = UUID.randomUUID();

        assertThatThrownBy(() -> router.shardForRoom(room))
                .isInstanceOf(UnknownRoomException.class)
                .hasMessageContaining(room.toString());
    }

    @Test
    void quoteAndBookingAreRoutedThroughTheBookingLocator() {
        UUID branch = UUID.randomUUID();
        router.assignShard(UUID.randomUUID());
        ShardId shard = router.assignShard(branch);
        UUID quote = UUID.randomUUID();
        UUID booking = UUID.randomUUID();
        locate(BookingReferenceType.QUOTE, quote, branch, shard);
        locate(BookingReferenceType.BOOKING, booking, branch, shard);

        assertThat(router.shardForQuote(quote)).isEqualTo(SHARD_2);
        assertThat(router.shardForBooking(booking)).isEqualTo(SHARD_2);
    }

    @Test
    void unknownQuoteOrBookingGivesAClearError() {
        UUID unknownId = UUID.randomUUID();

        assertThatThrownBy(() -> router.shardForQuote(unknownId))
                .isInstanceOf(UnknownBookingReferenceException.class)
                .hasMessageContaining("QUOTE " + unknownId);
        assertThatThrownBy(() -> router.shardForBooking(unknownId))
                .isInstanceOf(UnknownBookingReferenceException.class)
                .hasMessageContaining("BOOKING " + unknownId);
    }

    @Test
    void aShardTheDirectoryNamesButThisInstanceDoesNotHaveIsUnavailableNotAnInternalError() {
        UUID branch = UUID.randomUUID();
        DATABASES_UNDER_TEST.directory().update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 9)", branch);

        assertThatThrownBy(() -> router.assignShard(branch))
                .isInstanceOf(ShardUnavailableException.class)
                .hasMessageContaining("shard 9");
    }

    private UUID locateRoom(UUID branch) {
        UUID room = UUID.randomUUID();
        DATABASES_UNDER_TEST.directory().update(
                "INSERT INTO room_locator (room_id, branch_id, source_version) VALUES (?, ?, 1)", room, branch);
        return room;
    }

    private void locate(BookingReferenceType type, UUID id, UUID branch, ShardId shard) {
        DATABASES_UNDER_TEST.directory().update(
                "INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES (?, ?, ?, ?)",
                type.name(), id, branch, shard.value());
    }
}
