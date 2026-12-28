package com.roomscanner.pp.search.room;

import java.util.UUID;

import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Applies a room event to the search database of the room's country (search_listing) and to the directory (room_route).
 * The route is written last. So when the route has this version, the whole event was applied, and an event that failed
 * halfway is safe to apply again.
 */
@Component
class RoomListingProjector {

    private static final Logger log = LoggerFactory.getLogger(RoomListingProjector.class);

    private final SearchDatabases databases;
    private final SearchShardRouter router;

    RoomListingProjector(SearchDatabases databases, SearchShardRouter router) {
        this.databases = databases;
        this.router = router;
    }

    void apply(RoomUpserted room) {
        JdbcTemplate country = router.forCountry(room.countryCode());
        Route stored = storedRoute(room.roomId());
        if (stored != null && stored.sourceVersion() >= room.sourceVersion()) {
            log.debug("Skipped room {} version {}: not newer than stored", room.roomId(), room.sourceVersion());
            return;
        }
        if (stored != null && !stored.country().equals(room.countryCode())) {
            // The error handler sets the event aside in room_event_failure.
            throw new IllegalStateException("Room " + room.roomId() + " is stored in " + stored.country()
                    + " and cannot move to " + room.countryCode());
        }
        if (room.active()) {
            upsertListing(country, room);
            copyProviderProfile(country, room);
        } else {
            country.update("DELETE FROM search_listing WHERE room_id = ? AND source_version < ?", room.roomId(),
                    room.sourceVersion());
        }
        upsertRoute(room);
        if (storedRoute(room.roomId()).sourceVersion() > room.sourceVersion()) {
            // Another instance applied a newer event while this one was slow. If that event archived the room, the
            // listing written above must go again.
            country.update("DELETE FROM search_listing WHERE room_id = ? AND source_version = ?", room.roomId(),
                    room.sourceVersion());
        }
    }

    private Route storedRoute(UUID roomId) {
        return databases.directory().query("SELECT country_code, source_version FROM room_route WHERE room_id = ?",
                (row, index) -> new Route(row.getString(1), row.getLong(2)), roomId).stream().findFirst().orElse(null);
    }

    private static void upsertListing(JdbcTemplate country, RoomUpserted room) {
        country.update("""
                INSERT INTO search_listing (room_id, provider_id, branch_id, country_code, city_code, room_name,
                    room_type, amenities, price_amount, currency, quantity, capacity, bookable, available_from,
                    available_until, images, description, branch_address, source_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (room_id) DO UPDATE
                SET provider_id = excluded.provider_id, branch_id = excluded.branch_id,
                    city_code = excluded.city_code, room_name = excluded.room_name, room_type = excluded.room_type,
                    amenities = excluded.amenities, price_amount = excluded.price_amount,
                    currency = excluded.currency, quantity = excluded.quantity, capacity = excluded.capacity,
                    bookable = excluded.bookable, available_from = excluded.available_from,
                    available_until = excluded.available_until, images = excluded.images,
                    description = excluded.description, branch_address = excluded.branch_address,
                    source_version = excluded.source_version, updated_at = now()
                WHERE search_listing.source_version < excluded.source_version
                """,
                room.roomId(), room.providerId(), room.branchId(), room.countryCode(), room.cityCode(), room.name(),
                room.roomType(), room.amenities().toArray(String[]::new), room.pricePerNight().amount(),
                room.pricePerNight().currency(), room.quantity(), room.capacity(), room.bookable(),
                room.availableFrom(), room.availableUntil(), room.imageUrls(), room.description(),
                room.branchAddress(), room.sourceVersion());
    }

    /** A room event has no provider name, so a new room takes the profile from another room of its provider. */
    private static void copyProviderProfile(JdbcTemplate country, RoomUpserted room) {
        country.update("""
                UPDATE search_listing
                SET provider_name = profile.provider_name, provider_category = profile.provider_category,
                    logo_url = profile.logo_url
                FROM (SELECT provider_name, provider_category, logo_url FROM search_listing
                      WHERE provider_id = ? AND provider_name IS NOT NULL LIMIT 1) profile
                WHERE room_id = ? AND search_listing.provider_name IS NULL
                """, room.providerId(), room.roomId());
    }

    private void upsertRoute(RoomUpserted room) {
        databases.directory().update("""
                INSERT INTO room_route (room_id, country_code, source_version) VALUES (?, ?, ?)
                ON CONFLICT (room_id) DO UPDATE SET source_version = excluded.source_version, updated_at = now()
                WHERE room_route.source_version < excluded.source_version
                """, room.roomId(), room.countryCode(), room.sourceVersion());
    }

    private record Route(String country, long sourceVersion) {
    }
}
