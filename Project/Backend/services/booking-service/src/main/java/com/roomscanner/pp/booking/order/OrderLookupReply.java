package com.roomscanner.pp.booking.order;

import com.roomscanner.pp.messaging.ReplyError;

/** What PP decided about one order, sent as PP-06b {@code data} (contract §4.8). */
record OrderLookupReply(String orderId, String orderDecision, String bookingId, BookingSummary booking, ReplyError error) {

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
