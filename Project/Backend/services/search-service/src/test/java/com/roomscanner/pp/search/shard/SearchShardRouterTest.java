package com.roomscanner.pp.search.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

class SearchShardRouterTest extends SearchDatabasesTestSupport {

    @Test
    void eachCountryReadsItsOwnDatabase() {
        assertThat(databaseName(ROUTER.forCountry("VN"))).isEqualTo("search_vn");
        assertThat(databaseName(ROUTER.forCountry("US"))).isEqualTo("search_us");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"JP", "vn", ""})
    void refusesACountryItDoesNotCover(String country) {
        assertThatThrownBy(() -> ROUTER.forCountry(country))
                .isInstanceOf(UnknownCountryException.class).hasMessageContaining(String.valueOf(country));
    }

    @Test
    void findsTheDatabaseOfARoomInTheDirectory() {
        UUID roomId = UUID.randomUUID();
        route(roomId, "US");

        assertThat(databaseName(ROUTER.forRoom(roomId))).isEqualTo("search_us");
    }

    @Test
    void doesNotLookInTheCountriesForARoomTheDirectoryDoesNotKnow() {
        UUID roomId = addRoom(ROUTER.forCountry("VN"), "VN", "Lotus");

        assertThatThrownBy(() -> ROUTER.forRoom(roomId)).isInstanceOf(UnknownRoomException.class);
    }

    @Test
    void aRoomOfACountryThisInstanceLacksIsUnavailableNotUnknown() {
        UUID roomId = UUID.randomUUID();
        route(roomId, "JP");

        assertThatThrownBy(() -> ROUTER.forRoom(roomId)).isInstanceOf(SearchDatabaseUnavailableException.class);
    }

    private static void route(UUID roomId, String country) {
        DATABASES.directory().update("INSERT INTO room_route (room_id, country_code) VALUES (?, ?)", roomId, country);
    }

    private static String databaseName(JdbcTemplate database) {
        return database.queryForObject("SELECT current_database()", String.class);
    }
}
