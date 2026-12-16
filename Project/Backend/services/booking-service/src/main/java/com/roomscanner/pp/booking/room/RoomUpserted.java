package com.roomscanner.pp.booking.room;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of a {@code room.upserted} event on pp.room.events (published by the Room Service, M2-04).
 * {@code sourceVersion} increases with every change to the room.
 */
public record RoomUpserted(
        UUID roomId,
        UUID providerId,
        UUID branchId,
        String name,
        String status,
        Boolean bookable,
        LocalDate availableFrom,
        LocalDate availableUntil,
        Integer quantity,
        Integer capacity,
        Money pricePerNight,
        String timezone,
        Long sourceVersion) {

    public static final String TYPE = "room.upserted";

    public RoomUpserted {
        // Boxed types and null checks: a field missing from the event must be rejected, not read as 0 or false.
        Objects.requireNonNull(roomId, "roomId");
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(branchId, "branchId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(pricePerNight, "pricePerNight");
        Objects.requireNonNull(timezone, "timezone");
        Objects.requireNonNull(bookable, "bookable");
        Objects.requireNonNull(quantity, "quantity");
        Objects.requireNonNull(capacity, "capacity");
        Objects.requireNonNull(sourceVersion, "sourceVersion");
    }

    public record Money(Long amount, String currency) {

        public Money {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(currency, "currency");
        }
    }
}
