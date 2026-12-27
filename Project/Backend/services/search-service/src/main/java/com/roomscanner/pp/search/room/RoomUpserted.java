package com.roomscanner.pp.search.room;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of a {@code room.upserted} event on pp.room.events (published by the Room Service, M2-04), with the fields
 * Search needs. {@code sourceVersion} increases with every change to the room.
 */
record RoomUpserted(
        UUID roomId,
        UUID providerId,
        UUID branchId,
        String countryCode,
        String cityCode,
        String branchAddress,
        String name,
        String description,
        String roomType,
        List<String> amenities,
        List<Image> images,
        Integer capacity,
        Integer quantity,
        Money pricePerNight,
        LocalDate availableFrom,
        LocalDate availableUntil,
        Boolean bookable,
        String status,
        Long sourceVersion) {

    static final String TYPE = "room.upserted";

    RoomUpserted {
        // Boxed types and null checks: a field missing from the event must be rejected, not read as 0 or false.
        // Only the address and the two sale window dates may be missing.
        Objects.requireNonNull(roomId, "roomId");
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(branchId, "branchId");
        Objects.requireNonNull(countryCode, "countryCode");
        Objects.requireNonNull(cityCode, "cityCode");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(roomType, "roomType");
        amenities = List.copyOf(amenities); // also refuses a null inside the list
        images = List.copyOf(images);
        Objects.requireNonNull(capacity, "capacity");
        Objects.requireNonNull(quantity, "quantity");
        Objects.requireNonNull(pricePerNight, "pricePerNight");
        Objects.requireNonNull(bookable, "bookable");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(sourceVersion, "sourceVersion");
    }

    boolean active() {
        return "ACTIVE".equals(status);
    }

    /** Full-size URLs, the cover first. */
    String[] imageUrls() {
        return images.stream().sorted(Comparator.comparingInt(Image::sortOrder)).map(Image::url).toArray(String[]::new);
    }

    record Money(Long amount, String currency) {

        Money {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(currency, "currency");
        }
    }

    record Image(String url, int sortOrder) {

        Image {
            Objects.requireNonNull(url, "url");
        }
    }
}
