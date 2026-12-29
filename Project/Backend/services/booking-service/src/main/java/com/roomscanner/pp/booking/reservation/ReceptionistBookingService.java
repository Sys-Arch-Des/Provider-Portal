package com.roomscanner.pp.booking.reservation;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import com.roomscanner.pp.booking.reservation.BookingCancellation.Canceller;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.booking.shard.UnknownBookingReferenceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** The receptionist approves or cancels a paid booking (PP-MONEY-S01, contract §4.11). */
@Service
class ReceptionistBookingService implements ReceptionistBookingApi {

    private static final String ESCROW = "CAPTURED_HELD"; // CP holds the money until the approval

    private record Current(UUID providerId, String status, String paymentStatus) {}

    private final BookingDatabases databases;
    private final ShardRouter router;
    private final BookingOutcomes outcomes;
    private final BookingCancellation cancellation;
    private final MoneyReturn moneyReturn;

    ReceptionistBookingService(BookingDatabases databases, ShardRouter router, BookingOutcomes outcomes,
            BookingCancellation cancellation, MoneyReturn moneyReturn) {
        this.databases = databases;
        this.router = router;
        this.outcomes = outcomes;
        this.cancellation = cancellation;
        this.moneyReturn = moneyReturn;
    }

    /** The booking, its history and the messages to CP change together or not at all. */
    @Override
    public BookingChange approve(UUID providerId, UUID bookingId) {
        ShardId id = shardOf(bookingId);
        JdbcTemplate shard = databases.shard(id);
        return inTransaction(shard, () -> {
            Current booking = lockOwn(shard, bookingId, providerId);
            requireApprovable(booking);
            BookingChange approved = saveApproval(shard, bookingId);
            if (booking.paymentStatus().equals(ESCROW)) {
                moneyReturn.release(shard, bookingId);
            }
            outcomes.enqueue(id, bookingId);
            return approved;
        });
    }

    /** Like {@link #approve}, and the rooms become free in the same transaction. */
    @Override
    public BookingChange cancel(UUID providerId, UUID bookingId, String reason, String expectedStatus) {
        String text = reason == null ? "" : reason.strip();
        if (text.isEmpty() || !BookingCancellation.fits(text, BookingCancellation.MAX_REASON_LENGTH)) {
            throw BookingRefused.invalidReason(BookingCancellation.MAX_REASON_LENGTH);
        }
        if (expectedStatus == null) {
            throw BookingRefused.missingExpectedStatus();
        }
        ShardId id = shardOf(bookingId);
        JdbcTemplate shard = databases.shard(id);
        return inTransaction(shard, () -> {
            Current booking = lockOwn(shard, bookingId, providerId);
            if (!booking.status().equals(expectedStatus)) {
                throw BookingRefused.changed(booking.status());
            }
            return cancellation.cancel(id, shard, bookingId, Canceller.RECEPTIONIST, text);
        });
    }

    private static BookingChange inTransaction(JdbcTemplate shard, Supplier<BookingChange> change) {
        var tx = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
        return tx.execute(status -> change.get());
    }

    private ShardId shardOf(UUID bookingId) {
        try {
            return router.shardForBooking(bookingId);
        } catch (UnknownBookingReferenceException unknown) {
            throw BookingRefused.notFound();
        }
    }

    /**
     * Two actions on one booking wait for each other here; the second one then sees what the first one did. The payment
     * is locked too, or its status could be out of date after the wait.
     */
    private static Current lockOwn(JdbcTemplate shard, UUID bookingId, UUID providerId) {
        // No row: the order rolled back after it stored its locator.
        Current booking = shard.query("""
                SELECT b.provider_id, b.status, p.status AS payment_status
                FROM booking b JOIN payment p USING (booking_id)
                WHERE b.booking_id = ? FOR UPDATE OF b, p
                """, (row, index) -> new Current(row.getObject("provider_id", UUID.class), row.getString("status"),
                row.getString("payment_status")), bookingId).stream().findFirst().orElseThrow(BookingRefused::notFound);
        if (!booking.providerId().equals(providerId)) {
            throw BookingRefused.notFound(); // first, so the other refusals say nothing about someone else's booking
        }
        return booking;
    }

    private static void requireApprovable(Current booking) {
        if (!booking.status().equals("PENDING")) {
            throw BookingRefused.notPending(booking.status());
        }
        if (!Set.of("SUCCEEDED", ESCROW).contains(booking.paymentStatus())) {
            throw BookingRefused.paymentNotReceived(booking.paymentStatus());
        }
    }

    private static BookingChange saveApproval(JdbcTemplate shard, UUID bookingId) {
        // Reviews open at the start of the first stay day, in the property's time zone (contract D12).
        BookingChange approved = shard.queryForObject("""
                UPDATE booking SET status = 'APPROVED', version = version + 1, approved_at = now(), updated_at = now(),
                    review_eligible_from = check_in::timestamp AT TIME ZONE property_timezone
                WHERE booking_id = ? RETURNING status, version
                """, (row, index) -> new BookingChange(bookingId, row.getString("status"), row.getInt("version")), bookingId);
        shard.update("""
                INSERT INTO booking_status_history (booking_id, version, change_kind, from_status, to_status, actor)
                VALUES (?, ?, 'STATUS', 'PENDING', 'APPROVED', 'RECEPTIONIST')
                """, bookingId, approved.reservationVersion());
        return approved;
    }
}
