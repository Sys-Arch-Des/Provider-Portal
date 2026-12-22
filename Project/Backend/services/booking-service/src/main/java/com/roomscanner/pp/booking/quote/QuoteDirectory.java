package com.roomscanner.pp.booking.quote;

import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** PP contract §4.2. A directory claim must survive a retry on another Booking instance. */
@Repository
class QuoteDirectory {

    sealed interface Claim permits Bound, Rejected {}
    record Bound(UUID branchId, ShardId shard, String requestHash) implements Claim {}
    record Rejected(String code) implements Claim {}

    private final JdbcTemplate directory;

    QuoteDirectory(BookingDatabases databases) {
        directory = databases.directory();
    }

    Claim claim(QuoteRequest request) {
        String hash = request.stayHash();
        // This join repeats ShardRouter.shardForRoom on purpose: route and key must bind in one atomic statement.
        // If routing changes there, change it here too.
        // The unique key chooses one winner even if separate instances propose different rooms.
        directory.update("""
                INSERT INTO command_dispatch (origin_platform_code, command_type, business_key,
                    verified_customer_id, request_hash, branch_id, shard_id, state, rejection_code)
                SELECT ?, 'PP-08', ?, ?, ?, r.branch_id, m.shard_id,
                    CASE WHEN r.room_id IS NULL THEN 'DIRECTORY_REJECTED' ELSE 'BOUND' END,
                    CASE WHEN r.room_id IS NULL THEN 'ROOM_NOT_FOUND' END
                FROM (VALUES (CAST(? AS uuid))) AS requested(room_id)
                LEFT JOIN room_locator r ON r.room_id = requested.room_id
                LEFT JOIN branch_shard_map m ON m.branch_id = r.branch_id
                ON CONFLICT (origin_platform_code, command_type, business_key) DO NOTHING
                """, request.platformId(), request.quoteRequestId(), request.customerId(), hash, request.locatorId());

        // Use a separate READ COMMITTED statement so a concurrent winner is visible after ON CONFLICT.
        return directory.queryForObject("""
                SELECT verified_customer_id, request_hash, branch_id, shard_id, rejection_code
                FROM command_dispatch
                WHERE origin_platform_code = ? AND command_type = 'PP-08' AND business_key = ?
                """, (row, index) -> {
            if (!request.customerId().equals(row.getString("verified_customer_id"))
                    || !hash.equals(row.getString("request_hash"))) {
                return new Rejected("IDEMPOTENCY_CONFLICT");
            }
            String failure = row.getString("rejection_code");
            if (failure != null) {
                return new Rejected(failure);
            }
            return new Bound(row.getObject("branch_id", UUID.class), ShardId.of(row.getInt("shard_id")), hash);
        }, request.platformId(), request.quoteRequestId());
    }

    /** PP-04 and PP-10 carry only the quote, so they find its shard here. A repeated call changes nothing. */
    void recordQuote(UUID quoteId, Bound route) {
        directory.update("""
                INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('QUOTE', ?, ?, ?)
                ON CONFLICT (ref_type, ref_value) DO NOTHING
                """, quoteId, route.branchId(), route.shard().value());
    }
}
