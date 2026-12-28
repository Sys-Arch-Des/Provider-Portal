package com.roomscanner.pp.booking.reservation;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

import com.roomscanner.pp.booking.reservation.ReceptionistBookingApi.BookingChange;
import com.roomscanner.pp.booking.shard.ShardId;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Cancels a booking, frees its rooms and asks for the money back (contract §4.7), the same way for the receptionist and
 * the customer.
 */
@Component
class BookingCancellation {

    static final int MAX_REASON_LENGTH = 500;

    /** Characters as CP counts them: an emoji is one, not two. PostgreSQL cannot store NUL. */
    static boolean fits(String text, int limit) {
        return text.codePointCount(0, text.length()) <= limit && text.indexOf('\0') < 0;
    }

    enum Canceller {
        RECEPTIONIST("CANCELLED_BY_PROVIDER", "PROVIDER_CANCELLED"),
        CUSTOMER("CANCELLED_BY_CUSTOMER", "CUSTOMER_CANCELLED");

        private final String bookingStatus;
        private final String moneyReason;

        Canceller(String bookingStatus, String moneyReason) {
            this.bookingStatus = bookingStatus;
            this.moneyReason = moneyReason;
        }
    }

    private record Current(String status, boolean beforeCheckInDay, LocalDate checkIn, LocalDate checkOut) {
        boolean cancellable() {
            return Set.of("PENDING", "APPROVED").contains(status) && beforeCheckInDay;
        }
    }

    private final MoneyReturn moneyReturn;
    private final BookingOutcomes outcomes;

    BookingCancellation(MoneyReturn moneyReturn, BookingOutcomes outcomes) {
        this.moneyReturn = moneyReturn;
        this.outcomes = outcomes;
    }

    /**
     * Call it in a transaction on {@code shard}, after checking whose booking it is.
     *
     * @throws BookingRefused if the booking is already over or its check-in day has started
     */
    BookingChange cancel(ShardId id, JdbcTemplate shard, UUID bookingId, Canceller by, String reason) {
        Current booking = lock(shard, bookingId);
        if (!booking.cancellable()) {
            throw BookingRefused.notCancellable(booking.status());
        }
        BookingChange change = save(shard, bookingId, booking.status(), by, reason);
        freeNights(shard, bookingId, ChronoUnit.DAYS.between(booking.checkIn(), booking.checkOut()));
        moneyReturn.request(shard, bookingId, by.moneyReason);
        outcomes.enqueue(id, bookingId); // last: it tells CP that the return is pending
        return change;
    }

    /** The cutoff is our proposal for contract D18, still open with CP: until the check-in day starts at the property. */
    private static Current lock(JdbcTemplate shard, UUID bookingId) {
        return shard.queryForObject("""
                SELECT status, check_in, check_out,
                    (statement_timestamp() AT TIME ZONE property_timezone)::date < check_in AS before_check_in_day
                FROM booking WHERE booking_id = ? FOR UPDATE
                """, (row, index) -> new Current(row.getString("status"), row.getBoolean("before_check_in_day"),
                row.getObject("check_in", LocalDate.class), row.getObject("check_out", LocalDate.class)), bookingId);
    }

    private static BookingChange save(JdbcTemplate shard, UUID bookingId, String from, Canceller by, String reason) {
        BookingChange change = shard.queryForObject("""
                UPDATE booking SET status = ?, version = version + 1, cancelled_by = ?, cancellation_reason = ?,
                    cancelled_at = now(), updated_at = now()
                WHERE booking_id = ? RETURNING status, version
                """, (row, index) -> new BookingChange(bookingId, row.getString("status"), row.getInt("version")),
                by.bookingStatus, by.name(), reason, bookingId);
        shard.update("""
                INSERT INTO booking_status_history (booking_id, version, change_kind, from_status, to_status, actor)
                VALUES (?, ?, 'STATUS', ?, ?, ?)
                """, bookingId, change.reservationVersion(), from, change.bookingStatus(), by.name());
        return change;
    }

    /** Locks the nights in date order, as PP-08 and PP-04 do, so they cannot block each other for ever. */
    private static void freeNights(JdbcTemplate shard, UUID bookingId, long nights) {
        int freed = shard.update("""
                WITH locked AS (
                    SELECT d.room_id, d.stay_date, b.quantity FROM booking b
                    JOIN room_inventory_day d ON d.room_id = b.room_id
                        AND d.stay_date >= b.check_in AND d.stay_date < b.check_out
                    WHERE b.booking_id = ?
                    ORDER BY d.stay_date FOR UPDATE OF d
                )
                UPDATE room_inventory_day d SET reserved_quantity = d.reserved_quantity - locked.quantity
                FROM locked WHERE d.room_id = locked.room_id AND d.stay_date = locked.stay_date
                """, bookingId);
        if (freed != nights) {
            throw new DataIntegrityViolationException("Incomplete nightly ledger for booking " + bookingId);
        }
    }
}
