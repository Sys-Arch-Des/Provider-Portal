package com.roomscanner.pp.booking.order;

import java.sql.Timestamp;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.roomscanner.pp.booking.order.OrderDirectory.Bound;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Turns a held quote into a {@code PENDING} booking (contract §4.5 step 3), in the caller's shard transaction with the
 * quote locked. A failure here rolls everything back, so the rooms stay held and CP's resend can try again.
 */
final class ReservationWriter implements OrderService.BookingWriter {

    @Override
    public void accept(JdbcTemplate shard, OrderRequest order, Bound route) {
        // Nights before the other rows: PP-08 and the expiry job also lock the quote first and then its nights.
        moveNightsToReserved(shard, order);
        UUID booking = UUID.randomUUID();
        insertBooking(shard, order, booking);
        shard.update("""
                INSERT INTO order_decision (platform_code, order_id, customer_id, requested_quote_id, quote_id, branch_id,
                    request_hash, decision, booking_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'ACCEPTED', ?)
                """, order.platformId(), order.orderId(), order.customerId(), order.quoteId(), order.locatorId(),
                route.branchId(), route.requestHash(), booking);
        insertPayment(shard, order, booking);
        shard.update("""
                INSERT INTO booking_status_history (booking_id, version, change_kind, to_status, actor)
                VALUES (?, 1, 'STATUS', 'PENDING', 'CUSTOMER')
                """, booking);
        requireOne(shard.update("""
                UPDATE booking_quote SET hold_status = 'CONVERTED', used_by_order_id = ?
                WHERE quote_id = ? AND hold_status = 'HELD'
                """, order.orderId(), order.locatorId()), "held quote");
    }

    /** One statement, so a night is never free in between. */
    private static void moveNightsToReserved(JdbcTemplate shard, OrderRequest order) {
        int moved = shard.update("""
                WITH locked AS (
                    SELECT d.room_id, d.stay_date, n.quantity FROM quote_hold_night n
                    JOIN room_inventory_day d USING (room_id, stay_date)
                    WHERE n.quote_id = ?
                    ORDER BY d.stay_date FOR UPDATE OF d
                )
                UPDATE room_inventory_day d
                SET held_quantity = d.held_quantity - locked.quantity,
                    reserved_quantity = d.reserved_quantity + locked.quantity
                FROM locked WHERE d.room_id = locked.room_id AND d.stay_date = locked.stay_date
                """, order.locatorId());
        if (moved != ChronoUnit.DAYS.between(order.checkIn(), order.checkOut())) {
            throw new DataIntegrityViolationException("Incomplete nightly ledger for the paid hold");
        }
    }

    /** Price and stay come from the quote. The room's name and timezone are copied, so a later change does not move them. */
    private static void insertBooking(JdbcTemplate shard, OrderRequest order, UUID booking) {
        requireOne(shard.update("""
                INSERT INTO booking (booking_id, platform_code, order_id, quote_id, provider_id, branch_id, room_id,
                    room_name, customer_id, customer_name, customer_email, membership, check_in, check_out, quantity,
                    adults, children, total_amount, currency, discount_package_id, status, version, property_timezone)
                SELECT ?, q.platform_code, ?, q.quote_id, q.provider_id, q.branch_id, q.room_id,
                    r.name, q.customer_id, ?, ?, q.membership, q.check_in, q.check_out, q.quantity,
                    q.adults, q.children, q.total_amount, q.currency, q.discount_package_id, 'PENDING', 1, r.timezone
                FROM booking_quote q JOIN room_snapshot r USING (room_id)
                WHERE q.quote_id = ?
                """, booking, order.orderId(), order.customerName(), order.customerEmail(), order.locatorId()), "booking");
    }

    /** PP's copy of what CP reported. The unique columns stop one payment from paying twice on this shard. */
    private static void insertPayment(JdbcTemplate shard, OrderRequest order, UUID booking) {
        shard.update("""
                INSERT INTO payment (payment_id, platform_code, order_id, booking_id, cp_payment_id, payment_provider,
                    status, base_amount, base_currency, gateway_amount, gateway_currency, capture_reference, paid_at, fx_rate)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), order.platformId(), order.orderId(), booking, order.cpPaymentId(),
                order.paymentProvider(), order.paymentStatus(), order.baseAmount().amount(), order.baseAmount().currency(),
                order.gatewayAmount().amount(), order.gatewayAmount().currency(), order.captureReference(),
                Timestamp.from(order.paidAt()), order.fxRate());
    }

    private static void requireOne(int rows, String what) {
        if (rows != 1) {
            throw new DataIntegrityViolationException("Expected one " + what + " but found " + rows);
        }
    }
}
