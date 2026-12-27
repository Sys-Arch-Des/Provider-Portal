package com.roomscanner.pp.booking.order;

import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Claims each PP-04 order once, before any shard write (contract §4.2). PP-08 does the same in QuoteDirectory. */
@Repository
class OrderDirectory {

    sealed interface Claim permits Bound, Rejected, Conflict {}
    /** Ask this shard for the decision. */
    record Bound(UUID branchId, ShardId shard, String requestHash) implements Claim {}
    /** The stored decision of an order whose quote does not exist, so it has no shard. */
    record Rejected(String code) implements Claim {}
    /** The order was already sent with other content. This is an error, not a decision about the order. */
    record Conflict() implements Claim {}

    private final JdbcTemplate directory;

    OrderDirectory(BookingDatabases databases) {
        directory = databases.directory();
    }

    Claim claim(OrderRequest request) {
        String hash = request.requestHash();
        // QUOTE_NOT_FOUND is final and makes CP return the money. It is safe because PP-08 answers with a quote only
        // after its locator is stored.
        directory.update("""
                INSERT INTO command_dispatch (origin_platform_code, command_type, business_key,
                    verified_customer_id, request_hash, branch_id, shard_id, state, rejection_code)
                SELECT ?, 'PP-04', ?, ?, ?, l.branch_id, l.shard_id,
                    CASE WHEN l.ref_value IS NULL THEN 'DIRECTORY_REJECTED' ELSE 'BOUND' END,
                    CASE WHEN l.ref_value IS NULL THEN 'QUOTE_NOT_FOUND' END
                FROM (VALUES (CAST(? AS uuid))) AS requested(quote_id)
                LEFT JOIN booking_locator l ON l.ref_type = 'QUOTE' AND l.ref_value = requested.quote_id
                ON CONFLICT (origin_platform_code, command_type, business_key) DO NOTHING
                """, request.platformId(), request.orderId(), request.customerId(), hash, request.locatorId());

        // Use a separate READ COMMITTED statement so a concurrent winner is visible after ON CONFLICT.
        return directory.queryForObject("""
                SELECT verified_customer_id, request_hash, branch_id, shard_id, rejection_code
                FROM command_dispatch
                WHERE origin_platform_code = ? AND command_type = 'PP-04' AND business_key = ?
                """, (row, index) -> {
            if (!request.customerId().equals(row.getString("verified_customer_id"))
                    || !hash.equals(row.getString("request_hash"))) {
                return new Conflict();
            }
            String rejection = row.getString("rejection_code");
            if (rejection != null) {
                return new Rejected(rejection);
            }
            return new Bound(row.getObject("branch_id", UUID.class), ShardId.of(row.getInt("shard_id")), hash);
        }, request.platformId(), request.orderId());
    }

    /** Approve, cancel and PP-05 carry only the booking, so they find its shard here. A repeated call changes nothing. */
    void recordBooking(UUID bookingId, Bound route) {
        directory.update("""
                INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('BOOKING', ?, ?, ?)
                ON CONFLICT (ref_type, ref_value) DO NOTHING
                """, bookingId, route.branchId(), route.shard().value());
    }
}
