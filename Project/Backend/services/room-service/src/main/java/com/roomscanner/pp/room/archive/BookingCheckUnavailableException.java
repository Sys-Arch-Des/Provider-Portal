package com.roomscanner.pp.room.archive;

/** Booking Service did not say whether the room has active bookings, so the room was not archived. */
public class BookingCheckUnavailableException extends RuntimeException {
}
