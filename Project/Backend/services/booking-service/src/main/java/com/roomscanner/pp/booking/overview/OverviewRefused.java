package com.roomscanner.pp.booking.overview;

import org.springframework.http.HttpStatus;

/** The provider may not see or archive this booking. Nothing was changed. */
class OverviewRefused extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    private OverviewRefused(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /** Also for another provider's booking, so nobody can find out which bookings exist. */
    static OverviewRefused notFound() {
        return new OverviewRefused(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "The booking does not exist.");
    }

    static OverviewRefused notArchivable(String bookingStatus) {
        return new OverviewRefused(HttpStatus.CONFLICT, "BOOKING_NOT_ARCHIVABLE",
                "Only a cancelled or completed booking can be archived. This one is " + bookingStatus + ".");
    }

    HttpStatus status() {
        return status;
    }

    String code() {
        return code;
    }
}
