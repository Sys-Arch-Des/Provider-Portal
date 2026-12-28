package com.roomscanner.pp.booking.order;

import java.time.Instant;
import java.time.LocalDate;

import com.roomscanner.pp.booking.reservation.BookingPayment;
import com.roomscanner.pp.messaging.ReplyError;

/** What PP decided about one order, sent as PP-06b {@code data} (contract §4.8). */
record OrderLookupReply(String orderId, String orderDecision, String bookingId, BookingSummary booking, ReplyError error) {

    /**
     * The booking as it is now. {@code providerName} and {@code branchAddress} are always null: no event brings them to
     * Booking yet.
     */
    record BookingSummary(String bookingId, String orderId, String platformId, String providerId, String providerName,
                          String branchId, String branchAddress, String roomId, String roomName, LocalDate checkIn,
                          LocalDate checkOut, int quantity, int adults, int children, int reservationVersion,
                          String bookingStatus, Money totalAmount, BookingPayment payment,
                          Instant reviewEligibleFrom, String reviewEligibilityStatus, String propertyTimeZone) {}

    static OrderLookupReply accepted(BookingSummary booking) {
        return new OrderLookupReply(booking.orderId(), "ACCEPTED", booking.bookingId(), booking, null);
    }

    static OrderLookupReply rejected(String orderId, Rejection reason) {
        return new OrderLookupReply(orderId, "REJECTED", null, null, reason.error());
    }

    /** No decision that this customer can see. CP asks again later and never returns money for it. */
    static OrderLookupReply unknown(String orderId) {
        return new OrderLookupReply(orderId, "UNKNOWN", null, null, null);
    }
}
