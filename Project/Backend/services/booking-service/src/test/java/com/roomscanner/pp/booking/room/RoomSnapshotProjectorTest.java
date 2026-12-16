package com.roomscanner.pp.booking.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RoomSnapshotProjectorTest extends BookingDatabasesTestSupport {

    private final ShardRouter router = new ShardRouter(DATABASES_UNDER_TEST);
    private final RoomSnapshotProjector projector = new RoomSnapshotProjector(DATABASES_UNDER_TEST, router);

    private final UUID room = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();

    @BeforeEach
    void emptyTables() {
        emptyAllTables();
    }

    @Test
    void firstEventFillsTheDirectoryAndTheBranchShard() {
        projector.apply(version(1, "Deluxe Double", 4));

        ShardId shard = router.shardForRoom(room);
        assertThat(snapshot(shard)).containsEntry("name", "Deluxe Double").containsEntry("quantity", 4);
        assertThat(router.assignShard(branch)).isEqualTo(shard);
    }

    @Test
    void repeatedEventChangesNothing() {
        projector.apply(version(1, "Deluxe Double", 4));
        ShardId shard = router.shardForRoom(room);
        Map<String, Object> before = snapshot(shard);

        projector.apply(version(1, "Deluxe Double", 4));

        assertThat(snapshot(shard)).isEqualTo(before);
        assertThat(branchCount()).isEqualTo(1);
    }

    @Test
    void olderVersionIsSkipped() {
        projector.apply(version(2, "Deluxe Double", 3));
        ShardId shard = router.shardForRoom(room);

        projector.apply(version(1, "Old name", 9));

        assertThat(snapshot(shard)).containsEntry("name", "Deluxe Double").containsEntry("quantity", 3);
        assertThat(locatorVersion()).isEqualTo(2);
    }

    @Test
    void newerVersionReplacesTheSnapshot() {
        projector.apply(version(1, "Deluxe Double", 4));

        projector.apply(version(2, "Deluxe Double River View", 5));

        assertThat(snapshot(router.shardForRoom(room)))
                .containsEntry("name", "Deluxe Double River View")
                .containsEntry("quantity", 5)
                .containsEntry("source_version", 2);
        assertThat(locatorVersion()).isEqualTo(2);
    }

    @Test
    void aLowerQuantityIsStoredAsIs() {
        projector.apply(version(1, "Deluxe Double", 4));

        projector.apply(version(2, "Deluxe Double", 1));

        assertThat(snapshot(router.shardForRoom(room))).containsEntry("quantity", 1);
    }

    @Test
    void aRoomNeverMovesToAnotherBranch() {
        projector.apply(version(1, "Deluxe Double", 4));
        ShardId shard = router.shardForRoom(room);
        UUID otherBranch = UUID.randomUUID();

        projector.apply(inBranch(otherBranch, 2, "Moved", 9));

        assertThat(snapshot(shard)).containsEntry("name", "Deluxe Double").containsEntry("quantity", 4);
        assertThat(router.shardForRoom(room)).isEqualTo(shard);
        assertThat(branchCount()).isEqualTo(1);
    }

    private RoomUpserted version(long sourceVersion, String name, int quantity) {
        return inBranch(branch, sourceVersion, name, quantity);
    }

    private RoomUpserted inBranch(UUID branchId, long sourceVersion, String name, int quantity) {
        return new RoomUpserted(room, UUID.randomUUID(), branchId, name, "ACTIVE", true, null, null, quantity, 2,
                new RoomUpserted.Money(1_200_000L, "VND"), "Asia/Ho_Chi_Minh", sourceVersion);
    }

    private Map<String, Object> snapshot(ShardId shard) {
        return DATABASES_UNDER_TEST.shard(shard).queryForMap(
                "SELECT name, quantity, source_version, updated_at FROM room_snapshot WHERE room_id = ?", room);
    }

    private int locatorVersion() {
        return DATABASES_UNDER_TEST.directory().queryForObject(
                "SELECT source_version FROM room_locator WHERE room_id = ?", Integer.class, room);
    }

    private int branchCount() {
        return DATABASES_UNDER_TEST.directory().queryForObject("SELECT count(*) FROM branch_shard_map", Integer.class);
    }
}
