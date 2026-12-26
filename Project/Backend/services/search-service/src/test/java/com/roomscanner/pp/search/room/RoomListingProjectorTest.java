package com.roomscanner.pp.search.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.room.RoomUpserted.Money;
import com.roomscanner.pp.search.shard.UnknownCountryException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

class RoomListingProjectorTest extends SearchDatabasesTestSupport {

    private static final UUID ROOM = UUID.randomUUID();
    private static final UUID PROVIDER = UUID.randomUUID();

    private final JdbcTemplate vietnam = ROUTER.forCountry("VN");
    private final RoomListingProjector projector = new RoomListingProjector(DATABASES, ROUTER);

    @Test
    void aNewerEventReplacesTheListingAndARepeatedOrOlderOneChangesNothing() {
        projector.apply(room(ROOM, "VN", "First", "ACTIVE", 1));
        projector.apply(room(ROOM, "VN", "Third", "ACTIVE", 3));
        projector.apply(room(ROOM, "VN", "Third again", "ACTIVE", 3));
        projector.apply(room(ROOM, "VN", "Second", "ACTIVE", 2));

        assertThat(roomNames(vietnam)).containsExactly("Third");
    }

    @Test
    void aRoomIsStoredInItsOwnCountryAndFoundByItsId() {
        projector.apply(room(ROOM, "US", "Broadway", "ACTIVE", 1));

        assertThat(roomNames(ROUTER.forRoom(ROOM))).containsExactly("Broadway");
        assertThat(roomNames(vietnam)).isEmpty();
    }

    @Test
    void anArchivedRoomLeavesSearchAndALateOlderEventDoesNotBringItBack() {
        projector.apply(room(ROOM, "VN", "Garden", "ACTIVE", 1));
        projector.apply(room(ROOM, "VN", "Garden", "ARCHIVED", 3));
        projector.apply(room(ROOM, "VN", "Garden", "ACTIVE", 2));

        assertThat(roomNames(vietnam)).isEmpty();
    }

    @Test
    void aRoomNeverChangesCountry() {
        projector.apply(room(ROOM, "VN", "Garden", "ACTIVE", 1));
        projector.apply(room(ROOM, "US", "Broadway", "ACTIVE", 2));

        assertThat(roomNames(vietnam)).containsExactly("Garden");
        assertThat(roomNames(ROUTER.forCountry("US"))).isEmpty();
    }

    @Test
    void refusesACountryWithoutADatabase() {
        assertThatThrownBy(() -> projector.apply(room(ROOM, "FR", "Seine", "ACTIVE", 1)))
                .isInstanceOf(UnknownCountryException.class);
    }

    @Test
    void anEventThatFailedHalfwayIsFinishedByTheNextTry() {
        RoomUpserted room = room(ROOM, "VN", "Garden", "ACTIVE", 1);
        DATABASES.directory().execute("ALTER TABLE room_route ADD CONSTRAINT no_writes CHECK (false) NOT VALID");
        try {
            assertThatThrownBy(() -> projector.apply(room)).isInstanceOf(DataAccessException.class);
        } finally {
            DATABASES.directory().execute("ALTER TABLE room_route DROP CONSTRAINT no_writes");
        }

        projector.apply(room);

        assertThat(roomNames(ROUTER.forRoom(ROOM))).containsExactly("Garden");
    }

    @Test
    void aNewRoomTakesTheProfileOfItsProviderAndAnUpdateKeepsIt() {
        projector.apply(room(UUID.randomUUID(), "VN", "Garden", "ACTIVE", 1));
        vietnam.update("UPDATE search_listing SET provider_name = 'Lotus', provider_category = 'HOTEL'");

        projector.apply(room(ROOM, "VN", "River", "ACTIVE", 1));
        projector.apply(room(ROOM, "VN", "River view", "ACTIVE", 2));

        assertThat(vietnam.queryForMap("SELECT room_name, provider_name, provider_category FROM search_listing "
                + "WHERE room_id = ?", ROOM)).containsEntry("room_name", "River view")
                .containsEntry("provider_name", "Lotus").containsEntry("provider_category", "HOTEL");
    }

    private static List<String> roomNames(JdbcTemplate database) {
        return database.queryForList("SELECT room_name FROM search_listing", String.class);
    }

    private static RoomUpserted room(UUID roomId, String country, String name, String status, long version) {
        return new RoomUpserted(roomId, PROVIDER, UUID.randomUUID(), country, "hcmc", null, name, "Quiet",
                "DOUBLE_BED", List.of("FREE_WIFI"), List.of(), 2, 4, new Money(1_200_000L, "VND"), null, null, true,
                status, version);
    }
}
