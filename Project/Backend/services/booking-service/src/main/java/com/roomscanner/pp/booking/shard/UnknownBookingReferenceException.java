package com.roomscanner.pp.booking.shard;

import java.util.UUID;

/** No booking_locator row for a quote or booking id. */
public class UnknownBookingReferenceException extends RuntimeException {

    public UnknownBookingReferenceException(BookingReferenceType type, UUID id) {
        super("No booking shard recorded for " + type + " " + id);
    }
}
