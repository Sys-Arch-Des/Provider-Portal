package com.roomscanner.pp.booking.overview;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * What the Bookings pages read. Field names follow the web app's {@code BookingListItem} and {@code BookingDetail}
 * (PP contract v0.6 BookingSummary plus what the provider's list needs). Dates are {@code YYYY-MM-DD} in the property's
 * time zone; moments are ISO 8601 in UTC, as text, so they look the same in every JSON setup.
 */
final class ProviderBookingViews {

    private ProviderBookingViews() {
    }

    /** Contract §1.4: minor units and an ISO 4217 currency. */
    record Money(long amount, String currency) {}

    /**
     * One row of the list.
     *
     * @param providerName null: the Booking Service does not store it yet (the room events do not carry it)
     * @param branchAddress null, for the same reason
     * @param customerName null when CP sent no name (PP-04 allows it)
     * @param receivedAt when the guest paid and the request arrived
     * @param archivedAt set while the provider keeps the booking in the Archived tab
     */
    record BookingListItem(UUID bookingId, String orderId, UUID providerId, String providerName, UUID branchId,
            String branchAddress, UUID roomId, String roomName, String checkIn, String checkOut, int quantity,
            int adults, int children, int reservationVersion, String bookingStatus, Money totalAmount,
            String propertyTimeZone, String customerName, String receivedAt, String archivedAt) {}

    /**
     * The money going back after a cancellation (the newest PP-09 for it). Never part of the booking's status.
     *
     * @param reference the payment provider's reference; null until there is one
     */
    record MoneyReturn(String status, String reference, String failureCode, String updatedAt) {}

    /**
     * One booking with what its own page shows.
     *
     * @param subtotalAmount the price before the discount; {@code totalAmount} is what the guest paid
     * @param discountPercent 10 means 10%; null without a discount
     * @param moneyReturn null when no money has to go back
     */
    record BookingDetail(UUID bookingId, String orderId, UUID providerId, String providerName, UUID branchId,
            String branchAddress, UUID roomId, String roomName, String checkIn, String checkOut, int quantity,
            int adults, int children, int reservationVersion, String bookingStatus, Money totalAmount,
            String propertyTimeZone, String customerName, String receivedAt, String archivedAt, String membership,
            Money subtotalAmount, BigDecimal discountPercent, String approvedAt, String reviewEligibleFrom,
            String cancelledAt, String cancellationReason, MoneyReturn moneyReturn) {}

    /**
     * The answer to Archive and Unarchive. Neither changes the status or the version: nothing changes for the guest.
     *
     * @param archivedAt null after Unarchive; always present, so the web app can tell it from an approve answer
     */
    record ArchiveChange(UUID bookingId, String bookingStatus, int reservationVersion, String archivedAt) {}

    /** The units of one room that are taken on one night. A room can have both, because it has several units. */
    record Night(int booked, int newRequests) {}

    /** @param nights one for each night, the first is {@code BranchNights.from} */
    record RoomNights(UUID roomId, List<Night> nights) {}

    /**
     * The next nights of the rooms in one branch.
     *
     * @param from tonight at the property; null when there are no rooms
     */
    record BranchNights(String from, List<RoomNights> rooms) {}

    /** ISO 8601 in UTC, or null. */
    static String moment(OffsetDateTime value) {
        return value == null ? null : value.toInstant().toString();
    }
}
