package com.roomscanner.pp.booking.quote;

/**
 * A quote step got no usable answer in time (contract §4.3 step 3), for example CP-04 timed out. The caller replies
 * {@code TEMPORARILY_UNAVAILABLE} and stores nothing, so an identical resend runs the quote again.
 * Never replace the missing answer with a default: a Premium customer would silently pay the full price.
 */
final class QuoteUnavailable extends RuntimeException {

    QuoteUnavailable(String message) {
        super(message);
    }
}
