package com.roomscanner.pp.booking.overview;

import java.util.List;
import java.util.UUID;

import com.roomscanner.pp.booking.overview.ProviderBookingViews.ArchiveChange;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.BookingDetail;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.BookingListItem;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The provider's Bookings pages (M2-62): the list, one booking, and Archive. Approve and cancel are in
 * {@code reservation.BookingController}. The Gateway sets the provider header and removes a client's own.
 */
@RestController
@RequestMapping("/api/v1/bookings")
class ProviderBookingController {

    static final String PROVIDER_HEADER = "X-Provider-Id";

    private final ProviderBookingQuery query;
    private final BookingArchive archive;

    ProviderBookingController(ProviderBookingQuery query, BookingArchive archive) {
        this.query = query;
        this.archive = archive;
    }

    @GetMapping
    List<BookingListItem> list(@RequestHeader(PROVIDER_HEADER) UUID providerId) {
        return query.list(providerId);
    }

    @GetMapping("/{bookingId}")
    BookingDetail detail(@RequestHeader(PROVIDER_HEADER) UUID providerId, @PathVariable UUID bookingId) {
        return query.detail(providerId, bookingId);
    }

    @PostMapping("/{bookingId}/archive")
    ArchiveChange archive(@RequestHeader(PROVIDER_HEADER) UUID providerId, @PathVariable UUID bookingId) {
        return archive.archive(providerId, bookingId);
    }

    @PostMapping("/{bookingId}/unarchive")
    ArchiveChange unarchive(@RequestHeader(PROVIDER_HEADER) UUID providerId, @PathVariable UUID bookingId) {
        return archive.unarchive(providerId, bookingId);
    }
}
