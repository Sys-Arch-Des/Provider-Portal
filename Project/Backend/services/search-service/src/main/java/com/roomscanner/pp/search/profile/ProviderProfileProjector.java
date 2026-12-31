package com.roomscanner.pp.search.profile;

import com.roomscanner.pp.search.shard.EveryCountry;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Writes a provider's name, category and logo to search_provider_profile in every country's search database, and from
 * there to the provider's listings (M2-67).
 *
 * <p>Only a newer version replaces the stored one, so the same event twice, or an older one, changes nothing.
 *
 * <p>Room events and profile events are handled at the same time and in any order. Each side first saves its own row
 * and then reads the other's: this class saves the profile and then fills the listings; RoomListingProjector saves the
 * listing and then calls {@link #fillListings}. Whichever saves last sees the other's row, so no room stays without its
 * name. That only holds while the two steps are separate transactions.
 */
@Component
public class ProviderProfileProjector {

    private final EveryCountry countries;

    ProviderProfileProjector(SearchDatabases databases, SearchShardRouter router) {
        this.countries = new EveryCountry(databases, router);
    }

    void apply(ProviderProfileUpdated profile) {
        countries.write(country -> {
            country.update("""
                    INSERT INTO search_provider_profile (provider_id, name, category, logo_url, version)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (provider_id) DO UPDATE
                    SET name = excluded.name, category = excluded.category, logo_url = excluded.logo_url,
                        version = excluded.version, updated_at = now()
                    WHERE search_provider_profile.version < excluded.version
                    """, profile.providerId(), profile.name(), profile.category(), profile.logoUrl(), profile.version());
            // Also for a version that is stored already: an earlier try may have stopped between the two steps.
            fillListings(country, profile.providerId());
        });
    }

    /**
     * Copies the stored profile to the provider's listings that show an older one. The version is compared on the
     * listing itself, so a slow writer that read an older profile cannot replace a newer one.
     */
    public static void fillListings(JdbcTemplate country, UUID providerId) {
        country.update("""
                UPDATE search_listing
                SET provider_name = profile.name, provider_category = profile.category, logo_url = profile.logo_url,
                    profile_version = profile.version
                FROM search_provider_profile profile
                WHERE search_listing.provider_id = ? AND profile.provider_id = search_listing.provider_id
                  AND search_listing.profile_version < profile.version
                """, providerId);
    }
}
