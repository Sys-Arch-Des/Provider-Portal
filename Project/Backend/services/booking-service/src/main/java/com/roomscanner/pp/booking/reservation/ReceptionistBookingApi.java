package com.roomscanner.pp.booking.reservation;

import java.util.UUID;

/** Internal interface (C4 "Booking Service"): what a receptionist can do with the provider's own bookings. */
interface ReceptionistBookingApi {

    /** How the booking is after the action. */
    record BookingChange(UUID bookingId, String bookingStatus, int reservationVersion) {}

    /** @throws BookingRefused if the booking is unknown, not this provider's, not pending, or its money is still held */
    BookingChange approve(UUID providerId, UUID bookingId);

    /**
     * @param reason why, 1 to 500 characters
     * @param expectedStatus the status the receptionist saw. Decline and Cancel both come here, so without it a Decline
     *         from an old list would cancel a booking that a colleague has just approved
     * @throws BookingRefused if the reason or the expected status is not valid, or the booking is unknown, not this
     *         provider's, no longer in the expected status, already over, or its check-in day has started
     */
    BookingChange cancel(UUID providerId, UUID bookingId, String reason, String expectedStatus);
}
