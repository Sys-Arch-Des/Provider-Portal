package com.roomscanner.pp.search.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.query.ListingQuery;
import com.roomscanner.pp.search.query.ProviderCategory;
import com.roomscanner.pp.search.query.ProviderSummary;
import com.roomscanner.pp.search.query.SearchCriteria;
import com.roomscanner.pp.search.query.SearchRepository;
import com.roomscanner.pp.search.query.SearchService;
import com.roomscanner.pp.search.query.Stay;
import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** M2-67 on real PostgreSQL: a provider's name, category and logo from the Account Service in every search database. */
class ProviderProfileProjectorTest extends SearchDatabasesTestSupport {

    private static final String LOGO = "https://portal.example.test/api/v1/providers/p/logo/l.webp";

    private final JdbcTemplate vietnam = ROUTER.forCountry("VN");
    private final JdbcTemplate unitedStates = ROUTER.forCountry("US");
    private final ProviderProfileProjector projector = new ProviderProfileProjector(DATABASES, ROUTER);
    private final SearchService search = new SearchService(new SearchRepository(ROUTER));
    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final UUID provider = UUID.randomUUID();

    @Test
    void theProfileReachesEveryRoomOfTheProviderInEveryCountryAndNoOtherProvider() {
        UUID other = addRoom(vietnam, "VN", "Mai");
        List<UUID> rooms = List.of(newRoom(vietnam, "VN"), newRoom(vietnam, "VN"));
        UUID abroad = newRoom(unitedStates, "US");

        projector.apply(profile("Lotus", "HOTEL", LOGO, 1));

        for (UUID room : rooms) {
            assertThat(shown(vietnam, room)).containsExactly("Lotus", "HOTEL", LOGO);
        }
        assertThat(shown(unitedStates, abroad)).containsExactly("Lotus", "HOTEL", LOGO);
        assertThat(shown(vietnam, other)).containsExactly("Mai", "HOMESTAY", null);
    }

    @Test
    void theSameEventTwiceOrAnOlderOneChangesNothingAndANewerOneReplacesEverything() {
        UUID room = newRoom(vietnam, "VN");
        projector.apply(profile("Second", "HOTEL", LOGO, 2));

        projector.apply(profile("Repeated", "RESORT", null, 2));
        projector.apply(profile("First", "RESORT", null, 1));
        assertThat(shown(vietnam, room)).containsExactly("Second", "HOTEL", LOGO);
        // A room that is added now takes the stored profile, so that must still be the newest one too.
        assertThat(vietnam.queryForObject("SELECT name FROM search_provider_profile WHERE provider_id = ?", String.class,
                provider)).isEqualTo("Second");

        projector.apply(profile("Third", null, null, 3));
        assertThat(shown(vietnam, room)).containsExactly("Third", null, null);
    }

    /** The live tests typed the name in by hand. Such a row has no version, so the first event replaces it. */
    @Test
    void aNameThatWasTypedInByHandIsReplaced() {
        UUID room = newRoom(vietnam, "VN");
        vietnam.update("UPDATE search_listing SET provider_name = 'By hand', provider_category = 'RESORT'");

        projector.apply(profile("Lotus", "HOTEL", null, 1));

        assertThat(shown(vietnam, room)).containsExactly("Lotus", "HOTEL", null);
    }

    @Test
    void theNameIsFoundWithAKeywordAndTheCategoryFilterWorks() {
        newRoom(vietnam, "VN");
        assertThat(found("", Set.of())).isEmpty(); // the contract promises a name, so without one it is left out

        projector.apply(profile("Khách sạn Đà Nẵng", "HOTEL", LOGO, 1));

        assertThat(found("da nang", Set.of())).singleElement().satisfies(summary -> {
            assertThat(summary.providerId()).isEqualTo(provider);
            assertThat(summary.name()).isEqualTo("Khách sạn Đà Nẵng");
            assertThat(summary.category()).isEqualTo("HOTEL");
            assertThat(summary.logoUrl()).isEqualTo(LOGO);
        });
        assertThat(found("", Set.of(ProviderCategory.HOTEL))).hasSize(1);
        assertThat(found("", Set.of(ProviderCategory.RESORT))).isEmpty();

        projector.apply(profile("Sông Hàn", "RESORT", LOGO, 2));
        assertThat(found("khach san", Set.of())).isEmpty(); // the old name is gone
        assertThat(found("song han", Set.of(ProviderCategory.RESORT))).hasSize(1);
    }

    /** Registration does not ask for the type of property. The provider chooses it later on the profile (#290). */
    @Test
    void aProviderIsFoundOnceATypeOfPropertyIsChosen() {
        newRoom(vietnam, "VN");
        projector.apply(profile("Lotus", null, null, 1));
        assertThat(found("lotus", Set.of())).isEmpty();

        projector.apply(profile("Lotus", "HOTEL", null, 2));

        assertThat(found("lotus", Set.of())).hasSize(1);
        assertThat(found("", Set.of(ProviderCategory.HOTEL))).hasSize(1);
    }

    @Test
    void theLongestNameTheAccountServiceAllowsIsStored() {
        UUID room = newRoom(vietnam, "VN");

        projector.apply(profile("ế".repeat(255), "HOTEL", null, 1));

        assertThat(shown(vietnam, room).getFirst()).isEqualTo("ế".repeat(255));
        assertThat(found("ế".repeat(100), Set.of())).hasSize(1);
    }

    @Test
    void aCountryThatIsDownDoesNotHoldBackTheOthersAndTheEventIsTriedAgain() {
        UUID here = newRoom(vietnam, "VN");
        UUID abroad = newRoom(unitedStates, "US");
        var usDown = new ProviderProfileProjector(DATABASES, new SearchShardRouter(DATABASES) {
            @Override
            public JdbcTemplate forCountry(String country) {
                if (country.equals("US")) {
                    throw new SearchDatabaseUnavailableException("US");
                }
                return super.forCountry(country);
            }
        });

        assertThatThrownBy(() -> usDown.apply(profile("Lotus", "HOTEL", null, 1)))
                .isInstanceOf(SearchDatabaseUnavailableException.class); // the error handler tries again
        assertThat(shown(vietnam, here)).containsExactly("Lotus", "HOTEL", null); // US comes first, VN is written anyway

        projector.apply(profile("Lotus", "HOTEL", null, 1));
        assertThat(shown(unitedStates, abroad)).containsExactly("Lotus", "HOTEL", null);
    }

    /** The profile is stored but the listings are not: the next try of the same version must still finish them. */
    @Test
    void anEventThatFailedHalfwayIsFinishedByTheNextTry() {
        UUID room = newRoom(vietnam, "VN");
        vietnam.execute("ALTER TABLE search_listing ADD CONSTRAINT no_names CHECK (provider_name IS NULL) NOT VALID");
        try {
            assertThatThrownBy(() -> projector.apply(profile("Lotus", "HOTEL", null, 1)))
                    .isInstanceOf(DataAccessException.class);
        } finally {
            vietnam.execute("ALTER TABLE search_listing DROP CONSTRAINT no_names");
        }

        projector.apply(profile("Lotus", "HOTEL", null, 1));

        assertThat(shown(vietnam, room)).containsExactly("Lotus", "HOTEL", null);
    }

    /**
     * Two instances: one holds the listing while it writes version 2, the other read version 1 before that and waits
     * for the listing. Version 1 must not land on top of version 2.
     */
    @Test
    void aSlowOlderWriteDoesNotReplaceANewerOne() throws Exception {
        UUID room = newRoom(vietnam, "VN");
        CompletableFuture<Void> older;
        try (var newer = vietnam.getDataSource().getConnection()) {
            newer.setAutoCommit(false);
            newer.createStatement().execute("UPDATE search_listing SET provider_name = 'Newer', "
                    + "provider_category = 'HOTEL', profile_version = 2 WHERE room_id = '" + room + "'");
            older = CompletableFuture.runAsync(() -> projector.apply(profile("Older", "RESORT", null, 1)));
            awaitLockWait();
            newer.commit();
            newer.setAutoCommit(true);
        }
        older.get(10, TimeUnit.SECONDS);

        assertThat(shown(vietnam, room)).containsExactly("Newer", "HOTEL", null);
    }

    @Test
    void anEventWithoutItsProviderNameOrVersionIsRefused() {
        Map<String, Object> payload = new HashMap<>(Map.of("providerId", provider.toString(), "name", "Lotus", "version", 1));
        assertThat(codec.convert(codec.toTree(payload), ProviderProfileUpdated.class))
                .isEqualTo(profile("Lotus", null, null, 1));
        for (String field : List.of("providerId", "name", "version")) {
            Map<String, Object> incomplete = new HashMap<>(payload);
            incomplete.remove(field);
            assertThatThrownBy(() -> codec.convert(codec.toTree(incomplete), ProviderProfileUpdated.class)).as(field)
                    .isInstanceOf(InvalidEnvelopeException.class);
        }
    }

    private ProviderProfileUpdated profile(String name, String category, String logoUrl, long version) {
        return new ProviderProfileUpdated(provider, name, category, logoUrl, version);
    }

    /** A room of this test's provider that has no profile yet. */
    private UUID newRoom(JdbcTemplate database, String country) {
        UUID room = addRoom(database, country, null, null, "DOUBLE_BED", "FREE_WIFI", "Quiet");
        database.update("UPDATE search_listing SET provider_id = ? WHERE room_id = ?", provider, room);
        return room;
    }

    private static List<String> shown(JdbcTemplate database, UUID room) {
        return database.queryForObject("SELECT provider_name, provider_category, logo_url FROM search_listing "
                + "WHERE room_id = ?", (row, index) -> Arrays.asList(row.getString(1), row.getString(2), row.getString(3)),
                room);
    }

    private List<ProviderSummary> found(String keyword, Set<ProviderCategory> categories) {
        return search.findProviders(new SearchCriteria(
                new ListingQuery("VN", "da-nang", keyword, Set.of(), categories, Set.of()),
                new Stay(LocalDate.parse("2027-01-10"), LocalDate.parse("2027-01-12")), 2, 0, 1), null, 10).items();
    }

    private void awaitLockWait() throws InterruptedException {
        for (int i = 0; i < 400; i++) {
            if (vietnam.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                    + "AND wait_event_type = 'Lock'", Integer.class) > 0) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Nothing waited for a lock");
    }
}
