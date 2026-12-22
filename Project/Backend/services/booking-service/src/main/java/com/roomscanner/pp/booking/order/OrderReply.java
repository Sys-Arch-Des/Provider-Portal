package com.roomscanner.pp.booking.order;

import java.time.Instant;
import java.time.LocalDate;

import com.roomscanner.pp.messaging.ReplyError;

/** The decision on one order, sent as PP-04 {@code data} (contract §4.5). A rejection is a decision, not an envelope error. */
sealed interface OrderReply {

    record Accepted(String orderId, String orderDecision, String bookingId, String platformId, String providerId,
                    String branchId, String bookingStatus, int reservationVersion, LocalDate checkIn, LocalDate checkOut,
                    Instant reviewEligibleFrom, String reviewEligibilityStatus, String propertyTimeZone, Payment payment,
                    ReplyError error) implements OrderReply {}

    record Rejected(String orderId, String orderDecision, String bookingId, ReplyError error) implements OrderReply {}

    record Payment(String paymentProvider, String cpPaymentId, String status, String captureReference,
                   String releaseReference, String refundReference, String returnPayoutReference,
                   String returnPayoutStatus, String payoutReference) {}

    static OrderReply rejected(String orderId, Rejection reason) {
        return new Rejected(orderId, "REJECTED", null, reason.error());
    }
}
