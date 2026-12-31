package com.roomscanner.pp.booking.order;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;

import com.roomscanner.pp.booking.reservation.BookingPayment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataRetrievalFailureException;

/**
 * The booking as it is now, for CP (PP-06a and PP-06b, contract §4.8). {@code providerName} and {@code branchAddress} are
 * always null: no event brings them to Booking yet.
 */
record BookingSummary(String bookingId, String orderId, String platformId, String providerId, String providerName,
                      String branchId, String branchAddress, String roomId, String roomName, LocalDate checkIn,
                      LocalDate checkOut, int quantity, int adults, int children, int reservationVersion,
                      String bookingStatus, Money totalAmount, BookingPayment payment,
                      Instant reviewEligibleFrom, String reviewEligibilityStatus, String propertyTimeZone) {
    private static final Logger log = LoggerFactory.getLogger(BookingSummary.class);

    /**
     * Reads a row with {@code booking.*} and {@link BookingPayment#COLUMNS}.
     *
     * @throws DataRetrievalFailureException if the payment is missing. PP-04 stores both together, so data was lost
     */
    static BookingSummary from(ResultSet row) throws SQLException {
        if (row.getString("cp_payment_id") == null) {
            log.error("Booking {} has no payment", row.getString("booking_id"));
            throw new DataRetrievalFailureException("Booking without a payment");
        }
        String status = row.getString("status");
        Timestamp reviewFrom = row.getTimestamp("review_eligible_from");
        return new BookingSummary(row.getString("booking_id"), row.getString("order_id"),
                row.getString("platform_code"), row.getString("provider_id"), null, row.getString("branch_id"), null,
                row.getString("room_id"), row.getString("room_name"),
                row.getObject("check_in", LocalDate.class), row.getObject("check_out", LocalDate.class),
                row.getInt("quantity"), row.getInt("adults"), row.getInt("children"), row.getInt("version"), status,
                new Money(row.getLong("total_amount"), row.getString("currency")),
                BookingPayment.from(row), reviewFrom == null ? null : reviewFrom.toInstant(),
                BookingPayment.reviewEligibility(status), row.getString("property_timezone"));
    }
}
