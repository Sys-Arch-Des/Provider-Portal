package com.roomscanner.pp.booking.order;

import com.roomscanner.pp.messaging.ReplyError;

/**
 * Final decisions against a paid order (contract §4.5). The names are stored in {@code order_decision.error_code}, so a
 * resend gets the same error. The contract also lists {@code ROOM_NOT_FOUND}; PP never stores it, because a quote always
 * has its room and another room is a {@code QUOTE_MISMATCH}.
 */
enum Rejection {
    QUOTE_NOT_FOUND("The quote does not exist."),
    QUOTE_EXPIRED("The hold expired or was released, so the rooms are no longer held."),
    QUOTE_MISMATCH("The order does not match its quote."),
    QUOTE_ALREADY_USED("Another order already used this quote."),
    PAYMENT_MISMATCH("The payment does not match the quote or is not a verified payment."),
    CAPTURE_ALREADY_USED("This payment already belongs to another order.");

    private final String message;

    Rejection(String message) {
        this.message = message;
    }

    ReplyError error() {
        return new ReplyError(name(), message, false);
    }
}
