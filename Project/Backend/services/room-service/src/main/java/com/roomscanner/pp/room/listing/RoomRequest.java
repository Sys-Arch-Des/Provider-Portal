package com.roomscanner.pp.room.listing;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.Set;

/**
 * Body to create a room.
 *
 * @param maxGuests          guests per unit
 * @param quantity           how many identical rooms there are
 * @param pricePerNightMinor price in the smallest unit of the city's currency, which the server adds
 * @param availableFrom      first night on sale, or null for no limit; the same for {@code availableUntil}
 * @param bookable           true when left out
 * @param amenities          codes from the fixed list; none when left out
 */
public record RoomRequest(
        @NotBlank @Size(max = 200) String name,
        @Size(max = 5000) String description,
        @NotNull RoomType roomType,
        @NotNull @Positive Integer maxGuests,
        @NotNull @Positive Integer quantity,
        @NotNull @Positive Long pricePerNightMinor,
        LocalDate availableFrom,
        LocalDate availableUntil,
        Boolean bookable,
        Set<@NotNull String> amenities) {
}
