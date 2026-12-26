package com.roomscanner.pp.search.shard;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Picks the one search database a request may read. It never tries the countries one by one (PP-SEARCH-U01). */
@Component
public class SearchShardRouter {

    private final SearchDatabases databases;

    public SearchShardRouter(SearchDatabases databases) {
        this.databases = databases;
    }

    /** PP-01 and PP-02 name the country. */
    public JdbcTemplate forCountry(String country) {
        if (country == null || !databases.countries().contains(country)) {
            throw new UnknownCountryException(country);
        }
        return databases.country(country);
    }

    /** PP-03 has only the room ID, so the directory names the country. */
    public JdbcTemplate forRoom(UUID roomId) {
        String country = databases.directory()
                .queryForList("SELECT country_code FROM room_route WHERE room_id = ?", String.class, roomId)
                .stream().findFirst().orElseThrow(() -> new UnknownRoomException(roomId));
        if (!databases.countries().contains(country)) {
            // The room exists, so this is our configuration, not a wrong ID.
            throw new SearchDatabaseUnavailableException(country);
        }
        return databases.country(country);
    }
}
