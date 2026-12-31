package com.roomscanner.pp.booking.shard;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Finds the Booking shard through the Booking Directory DB (BE-M07, contract §4.2).
 * All rows of one branch live on one shard, so every lookup ends at branch_shard_map or booking_locator.
 */
public class ShardRouter {

    private final BookingDatabases databases;

    public ShardRouter(BookingDatabases databases) {
        this.databases = databases;
    }

    /** PP-08 carries only roomId: room_locator gives the branch, branch_shard_map gives the shard. */
    public ShardId shardForRoom(UUID roomId) {
        return routeForRoom(roomId).shard();
    }

    public record RoomRoute(ShardId shard, long sourceVersion) {}

    /** Read the expected snapshot version in the same directory lookup as the shard. */
    public RoomRoute routeForRoom(UUID roomId) {
        return directory().query("""
                SELECT m.shard_id, r.source_version
                FROM room_locator r
                JOIN branch_shard_map m ON m.branch_id = r.branch_id
                WHERE r.room_id = ?
                """, (row, index) -> new RoomRoute(configured(new ShardId(row.getShort("shard_id"))),
                        row.getLong("source_version")), roomId).stream().findFirst()
                .orElseThrow(() -> new UnknownRoomException(roomId));
    }

    /** PP-04 and PP-10 name the quote. */
    public ShardId shardForQuote(UUID quoteId) {
        return shardForReference(BookingReferenceType.QUOTE, quoteId);
    }

    /** Approve, cancel and PP-05 name the booking. */
    public ShardId shardForBooking(UUID bookingId) {
        return shardForReference(BookingReferenceType.BOOKING, bookingId);
    }

    /**
     * Returns the branch's shard, assigning one the first time the branch is seen.
     * A new branch goes to the shard with the fewest branches; ties go to the lowest shard id.
     * Once assigned, a branch never moves.
     */
    public ShardId assignShard(UUID branchId) {
        return shardForBranch(branchId).orElseGet(() -> assignNewBranch(branchId));
    }

    /** Empty while no room event of the branch has arrived. */
    public Optional<ShardId> shardForBranch(UUID branchId) {
        return findShard("SELECT shard_id FROM branch_shard_map WHERE branch_id = ?", branchId);
    }

    // Two events for the same new branch may race; the primary key keeps the first insert, both read it back.
    private ShardId assignNewBranch(UUID branchId) {
        directory().update("""
                INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, ?)
                ON CONFLICT (branch_id) DO NOTHING
                """, branchId, leastLoadedShard().value());
        return shardForBranch(branchId).orElseThrow();
    }

    private ShardId shardForReference(BookingReferenceType type, UUID id) {
        return findShard("SELECT shard_id FROM booking_locator WHERE ref_type = ? AND ref_value = ?", type.name(), id)
                .orElseThrow(() -> new UnknownBookingReferenceException(type, id));
    }

    private Optional<ShardId> findShard(String sql, Object... args) {
        return directory().queryForList(sql, Short.class, args).stream().findFirst().map(ShardId::new)
                .map(this::configured);
    }

    private ShardId configured(ShardId shard) {
        if (!databases.shardIds().contains(shard)) {
            throw new ShardUnavailableException(shard);
        }
        return shard;
    }

    private ShardId leastLoadedShard() {
        Map<Short, Integer> branchesPerShard = new HashMap<>();
        directory().query("SELECT shard_id, count(*) AS branches FROM branch_shard_map GROUP BY shard_id",
                row -> {
                    branchesPerShard.put(row.getShort("shard_id"), row.getInt("branches"));
                });
        return databases.shardIds().stream()
                .min(Comparator.<ShardId>comparingInt(id -> branchesPerShard.getOrDefault(id.value(), 0))
                        .thenComparing(ShardId::value))
                .orElseThrow();
    }

    private JdbcTemplate directory() {
        return databases.directory();
    }
}
