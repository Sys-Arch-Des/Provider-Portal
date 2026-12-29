package com.roomscanner.pp.booking.reservation;

import org.springframework.http.HttpStatus;

/** The receptionist's or customer's action is not allowed. Nothing was changed. */
class BookingRefused extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    private BookingRefused(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /** Also for another provider's booking, so nobody can find out which bookings exist. */
    static BookingRefused notFound() {
        return new BookingRefused(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "The booking does not exist.");
    }

    /** For PP-05 only. CP asks for this code, and the platform already knows its own booking. */
    static BookingRefused notOwner() {
        return new BookingRefused(HttpStatus.FORBIDDEN, "NOT_BOOKING_OWNER", "The booking belongs to another customer.");
    }

    static BookingRefused notPending(String bookingStatus) {
        return new BookingRefused(HttpStatus.CONFLICT, "BOOKING_NOT_PENDING",
                "Only a pending booking can be approved. This one is " + bookingStatus + ".");
    }

    static BookingRefused notCancellable(String bookingStatus) {
        return new BookingRefused(HttpStatus.CONFLICT, "BOOKING_NOT_CANCELLABLE",
                "Only a pending or approved booking can be cancelled, before the day of check-in. This one is "
                        + bookingStatus + ".");
    }

    static BookingRefused changed(String bookingStatus) {
        return new BookingRefused(HttpStatus.CONFLICT, "BOOKING_CHANGED",
                "The booking has changed since it was shown. It is now " + bookingStatus + ".");
    }

    static BookingRefused missingExpectedStatus() {
        return new BookingRefused(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "The expected status is required.");
    }

    static BookingRefused invalidReason(int maxLength) {
        return new BookingRefused(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "A reason of 1 to " + maxLength + " characters is required.");
    }

    static BookingRefused paymentNotReceived(String paymentStatus) {
        return new BookingRefused(HttpStatus.CONFLICT, "PAYMENT_NOT_RECEIVED",
                "The payment is not with the provider yet (" + paymentStatus + ").");
    }

    HttpStatus status() {
        return status;
    }

    String code() {
        return code;
    }
}
