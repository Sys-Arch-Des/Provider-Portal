package com.roomscanner.pp.room.outbox;

import com.roomscanner.pp.room.branch.Branch;
import com.roomscanner.pp.room.branch.ServiceCity;
import com.roomscanner.pp.room.listing.Money;
import com.roomscanner.pp.room.listing.Room;
import com.roomscanner.pp.room.listing.RoomType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code room.upserted}: the whole room, with what Booking needs for {@code room_snapshot} and
 * {@code room_locator} and Search for {@code search_listing}, so neither has to call back or wait for the branch event.
 * Consumers keep the highest {@code sourceVersion} per room.
 *
 * @param status {@code ACTIVE}, or {@code ARCHIVED} in the last event of a room: consumers stop offering it
 */
record RoomUpserted(
        UUID roomId,
        UUID branchId,
        UUID providerId,
        String countryCode,
        String cityCode,
        String branchAddress,
        String timezone,
        String name,
        String description,
        RoomType roomType,
        int capacity,
        int quantity,
        Money pricePerNight,
        LocalDate availableFrom,
        LocalDate availableUntil,
        boolean bookable,
        String status,
        List<String> amenities,
        List<Image> images,
        long sourceVersion,
        Instant updatedAt) {

    static final String TYPE = "room.upserted";

    record Image(String url, String thumbUrl, int sortOrder) {
    }

    static RoomUpserted of(Room room, Branch branch, ServiceCity city) {
        return new RoomUpserted(room.getRoomId(), room.getBranchId(), room.getProviderId(), branch.getCountryCode(),
                branch.getCityCode(), branch.getAddressLine(), city.getTimezone(), room.getName(),
                room.getDescription(), room.getRoomType(), room.getMaxGuests(), room.getQuantity(),
                room.getPricePerNight(), room.getAvailableFrom(), room.getAvailableUntil(), room.isBookable(),
                "ACTIVE", room.getAmenities(),
                room.getImages().stream()
                        .map(i -> new Image(i.getPublicUrl(), i.getThumbUrl(), i.getSortOrder())).toList(),
                room.getVersion(), room.getUpdatedAt());
    }

    /** The version after this one, with the same details, no longer on sale. */
    RoomUpserted archived(Instant at) {
        return new RoomUpserted(roomId, branchId, providerId, countryCode, cityCode, branchAddress, timezone, name,
                description, roomType, capacity, quantity, pricePerNight, availableFrom, availableUntil, false,
                "ARCHIVED", amenities, images, sourceVersion + 1, at);
    }
}
