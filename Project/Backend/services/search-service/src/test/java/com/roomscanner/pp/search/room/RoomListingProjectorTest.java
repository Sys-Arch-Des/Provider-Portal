package com.roomscanner.pp.search.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.room.RoomUpserted.Money;
import com.roomscanner.pp.search.shard.SearchShardRouter;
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

    /** The slow instance read the route before the other one applied the newer event. */
    @Test
    void aSlowInstanceDoesNotBringBackAnArchivedRoomOrDeleteALiveOne() {
        applySlowly(room(ROOM, "VN", "Old", "ACTIVE", 1),
                () -> projector.apply(room(ROOM, "VN", "Old", "ARCHIVED", 2)));
        assertThat(roomNames(vietnam)).isEmpty();

        applySlowly(room(ROOM, "VN", "Old", "ARCHIVED", 3),
                () -> projector.apply(room(ROOM, "VN", "New", "ACTIVE", 4)));
        assertThat(roomNames(vietnam)).containsExactly("New");
    }

    @Test
    void aRoomNeverChangesCountry() {
        projector.apply(room(ROOM, "VN", "Garden", "ACTIVE", 1));

        assertThatThrownBy(() -> projector.apply(room(ROOM, "US", "Broadway", "ACTIVE", 2)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("stored in VN");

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

    /** The profile came first (M2-67): the new room takes it, and an edit of the room keeps it. */
    @Test
    void aNewRoomTakesTheProfileOfItsProviderAndAnUpdateKeepsIt() {
        vietnam.update("INSERT INTO search_provider_profile (provider_id, name, category, logo_url, version) "
                + "VALUES (?, 'Lotus', 'HOTEL', 'https://portal.example.test/l.webp', 3)", PROVIDER);

        projector.apply(room(ROOM, "VN", "River", "ACTIVE", 1));
        projector.apply(room(ROOM, "VN", "River view", "ACTIVE", 2));

        assertThat(vietnam.queryForMap("SELECT room_name, provider_name, provider_category, logo_url, profile_version "
                + "FROM search_listing WHERE room_id = ?", ROOM)).containsEntry("room_name", "River view")
                .containsEntry("provider_name", "Lotus").containsEntry("provider_category", "HOTEL")
                .containsEntry("logo_url", "https://portal.example.test/l.webp").containsEntry("profile_version", 3L);
    }

    /**
     * Applies {@code slow} with a router that lets {@code meanwhile} run to its end after the slow one has read the
     * route and before it writes.
     */
    private void applySlowly(RoomUpserted slow, Runnable meanwhile) {
        var delayed = new JdbcTemplate(vietnam.getDataSource()) {
            private boolean first = true;

            @Override
            public int update(String sql, Object... args) {
                if (first) {
                    first = false;
                    meanwhile.run();
                }
                return super.update(sql, args);
            }
        };
        new RoomListingProjector(DATABASES, new SearchShardRouter(DATABASES) {
            @Override
            public JdbcTemplate forCountry(String country) {
                return delayed;
            }
        }).apply(slow);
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
