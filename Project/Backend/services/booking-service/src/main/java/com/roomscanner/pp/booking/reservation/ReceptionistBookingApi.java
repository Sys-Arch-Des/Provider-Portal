package com.roomscanner.pp.booking.reservation;

import java.util.UUID;

/** Internal interface (C4 "Booking Service"): what a receptionist can do with the provider's own bookings. */
interface ReceptionistBookingApi {

    record Approved(UUID bookingId, String bookingStatus, int reservationVersion) {}

    /** @throws BookingRefused if the booking is unknown, not this provider's, not pending, or its money is still held */
    Approved approve(UUID providerId, UUID bookingId);
}
