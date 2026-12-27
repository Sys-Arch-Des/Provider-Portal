package com.roomscanner.pp.booking.reservation;

import java.util.UUID;

import com.roomscanner.pp.booking.shard.ShardId;
import org.springframework.jdbc.core.JdbcTemplate;

/** A paid {@code PENDING} booking for 10 to 12 January 2027, as PP-04 leaves it: version 1, with its locator. */
record BookingFixture(UUID booking, UUID provider, UUID branch) {

    static BookingFixture pending(JdbcTemplate directory, JdbcTemplate shard, ShardId id) {
        var made = new BookingFixture(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        UUID quote = UUID.randomUUID();
        UUID room = UUID.randomUUID();
        String order = "o-" + made.booking;
        directory.update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, ?)", made.branch, id.value());
        directory.update("INSERT INTO booking_locator (ref_type, ref_value, branch_id, shard_id) VALUES ('BOOKING', ?, ?, ?)",
                made.booking, made.branch, id.value());
        shard.update("""
                INSERT INTO room_snapshot (room_id, provider_id, branch_id, name, status, bookable, quantity, capacity,
                    price_amount, currency, timezone, source_version)
                VALUES (?, ?, ?, 'Double', 'ACTIVE', true, 3, 2, 6000, 'USD', 'Asia/Ho_Chi_Minh', 1)
                """, room, made.provider, made.branch);
        shard.update("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    subtotal_amount, discount_amount, total_amount, currency, hold_status, expires_at, used_by_order_id)
                VALUES (?, 'platform-14', ?, repeat('a', 64), 'c-9', ?, ?, ?, '2027-01-10', '2027-01-12', 1, 2, 0,
                    'PREMIUM', 12000, 0, 12000, 'USD', 'CONVERTED', now(), ?)
                """, quote, "qr-" + quote, made.provider, made.branch, room, order);
        shard.update("""
                INSERT INTO booking (booking_id, platform_code, order_id, quote_id, provider_id, branch_id, room_id,
                    room_name, customer_id, membership, check_in, check_out, quantity, adults, children, total_amount,
                    currency, status, version, property_timezone)
                VALUES (?, 'platform-14', ?, ?, ?, ?, ?, 'Double', 'c-9', 'PREMIUM', '2027-01-10', '2027-01-12', 1, 2, 0,
                    12000, 'USD', 'PENDING', 1, 'Asia/Ho_Chi_Minh')
                """, made.booking, order, quote, made.provider, made.branch, room);
        shard.update("""
                INSERT INTO order_decision (platform_code, order_id, customer_id, requested_quote_id, quote_id, branch_id,
                    request_hash, decision, booking_id)
                VALUES ('platform-14', ?, 'c-9', ?, ?, ?, repeat('b', 64), 'ACCEPTED', ?)
                """, order, quote.toString(), quote, made.branch, made.booking);
        shard.update("""
                INSERT INTO payment (payment_id, platform_code, order_id, booking_id, cp_payment_id, payment_provider,
                    status, base_amount, base_currency, gateway_amount, gateway_currency, capture_reference, paid_at)
                VALUES (?, 'platform-14', ?, ?, ?, 'PAYPAL', 'SUCCEEDED', 12000, 'USD', 12000, 'USD', ?, now())
                """, UUID.randomUUID(), order, made.booking, "pay-" + made.booking, "cap-" + made.booking);
        shard.update("""
                INSERT INTO booking_status_history (booking_id, version, change_kind, to_status, actor)
                VALUES (?, 1, 'STATUS', 'PENDING', 'CUSTOMER')
                """, made.booking);
        return made;
    }
}
