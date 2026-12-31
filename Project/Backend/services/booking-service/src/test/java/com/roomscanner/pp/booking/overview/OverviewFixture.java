package com.roomscanner.pp.booking.overview;

import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Paid bookings as PP-04 leaves them, each in a branch of its own with its locator, for 10 to 12 January 2027. The guest
 * paid {@code paidDaysAgo} days before now.
 */
final class OverviewFixture {

    private OverviewFixture() {
    }

    static UUID book(BookingDatabases databases, ShardId id, UUID provider, String status, int paidDaysAgo) {
        UUID booking = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        UUID quote = UUID.randomUUID();
        UUID room = UUID.randomUUID();
        String order = "o-" + booking;
        JdbcTemplate directory = databases.directory();
        JdbcTemplate shard = databases.shard(id);
        directory.update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, ?)", branch, id.value());
        directory.update("INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('BOOKING', ?, ?, ?)",
                booking, branch, id.value());
        shard.update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable, quantity, capacity,
                    price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Double', 'ACTIVE', true, 3, 2, 6000, 'USD', 'Asia/Ho_Chi_Minh', 1)
                """, room, provider, branch);
        shard.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, discount_amount, total_amount, currency, hold_status, expires_at, used_by_order_id)
                VALUES (?, 'platform-14', ?, repeat('a', 64), 'c-9', ?, ?, ?, '2027-01-10', '2027-01-12', 1, 2, 0,
                    'PREMIUM', 12000, 0, 12000, 'USD', 'CONVERTED', now(), ?)
                """, quote, "qr-" + quote, provider, branch, room, order);
        shard.update("""
                INSERT INTO booking (booking_id, platform_code, order_id, quote_id, provider_id, branch_id, room_id,
                    room_name, customer_id, membership, check_in, check_out, quantity, adults, children, total_amount,
                    currency, status, version, property_timezone)
                VALUES (?, 'platform-14', ?, ?, ?, ?, ?, 'Double', 'c-9', 'PREMIUM', '2027-01-10', '2027-01-12', 1, 2, 0,
                    12000, 'USD', ?, 1, 'Asia/Ho_Chi_Minh')
                """, booking, order, quote, provider, branch, room, status);
        shard.update("""
                INSERT INTO order_decision (platform_code, order_id, customer_id, requested_quote_id, quote_id, branch_id,
                    request_hash, decision, booking_id)
                VALUES ('platform-14', ?, 'c-9', ?, ?, ?, repeat('b', 64), 'ACCEPTED', ?)
                """, order, quote.toString(), quote, branch, booking);
        shard.update("""
                INSERT INTO payment (payment_id, platform_code, order_id, booking_id, cp_payment_id, payment_provider,
                    status, base_amount, base_currency, gateway_amount, gateway_currency, capture_reference, paid_at)
                VALUES (?, 'platform-14', ?, ?, ?, 'PAYPAL', 'SUCCEEDED', 12000, 'USD', 12000, 'USD', ?,
                    now() - make_interval(days => ?))
                """, UUID.randomUUID(), order, booking, "pay-" + booking, "cap-" + booking, paidDaysAgo);
        shard.update("""
                INSERT INTO booking_status_history (booking_id, version, change_kind, to_status, actor)
                VALUES (?, 1, 'STATUS', 'PENDING', 'CUSTOMER')
                """, booking);
        return booking;
    }

    /** A PP-09 for the booking's payment, as {@code MoneyReturn} or an approval would store it. */
    static void operation(JdbcTemplate shard, UUID booking, String type, String status, String reason, String reference,
            String failure, int minutesAgo) {
        shard.update("""
                INSERT INTO payment_operation (operation_id, payment_id, idempotency_key, type, status, amount, currency,
                    reason_code, payload_hash, gateway_reference, failure_code, created_at, updated_at)
                SELECT ?, payment_id, ?, ?, ?, 12000, 'USD', ?, repeat('c', 64), ?, ?,
                    now() - make_interval(mins => ?), now() - make_interval(mins => ?)
                FROM payment WHERE booking_id = ?
                """, UUID.randomUUID(), "key-" + UUID.randomUUID(), type, status, reason, reference, failure, minutesAgo,
                minutesAgo, booking);
    }
}
