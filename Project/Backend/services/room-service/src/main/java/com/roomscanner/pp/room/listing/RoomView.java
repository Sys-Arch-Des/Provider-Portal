package com.roomscanner.pp.room.listing;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record RoomView(
        UUID roomId,
        UUID branchId,
        String name,
        String description,
        RoomType roomType,
        int maxGuests,
        int quantity,
        Money pricePerNight,
        LocalDate availableFrom,
        LocalDate availableUntil,
        boolean bookable,
        List<String> amenities,
        List<ImageView> images,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public record ImageView(UUID imageId, String url, String thumbUrl, int sortOrder, String altText) {
    }

    public static RoomView from(Room room) {
        return new RoomView(room.getRoomId(), room.getBranchId(), room.getName(), room.getDescription(),
                room.getRoomType(), room.getMaxGuests(), room.getQuantity(), room.getPricePerNight(),
                room.getAvailableFrom(), room.getAvailableUntil(), room.isBookable(), room.getAmenities(),
                room.getImages().stream()
                        .map(i -> new ImageView(i.getImageId(), i.getPublicUrl(), i.getThumbUrl(), i.getSortOrder(), i.getAltText()))
                        .toList(),
                room.getVersion(), room.getCreatedAt(), room.getUpdatedAt());
    }
}
