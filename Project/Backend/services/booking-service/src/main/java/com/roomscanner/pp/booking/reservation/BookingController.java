package com.roomscanner.pp.booking.reservation;

import java.util.UUID;

import com.roomscanner.pp.booking.reservation.ReceptionistBookingApi.Approved;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The receptionist's bookings, through the Gateway. The Gateway sets the provider header and removes a client's own. */
@RestController
@RequestMapping("/api/v1/bookings")
class BookingController {

    private static final String PROVIDER_HEADER = "X-Provider-Id";

    private final ReceptionistBookingApi bookings;

    BookingController(ReceptionistBookingApi bookings) {
        this.bookings = bookings;
    }

    @PostMapping("/{bookingId}/approve")
    Approved approve(@RequestHeader(PROVIDER_HEADER) UUID providerId, @PathVariable UUID bookingId) {
        return bookings.approve(providerId, bookingId);
    }
}
