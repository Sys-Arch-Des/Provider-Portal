package com.roomscanner.pp.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.shard.UnknownRoomException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** Rooms from the test support have 3 units for 2 guests each, at 450,000 VND, in Da Nang. */
class SearchServiceTest extends SearchDatabasesTestSupport {

    private static final Stay STAY = stay("2027-01-10", "2027-01-13"); // the nights of 10, 11 and 12 January

    private final SearchService service = new SearchService(new SearchRepository(ROUTER));
    private final JdbcTemplate vietnam = ROUTER.forCountry("VN");
    private UUID room;

    @BeforeEach
    void oneRoom() {
        room = addRoom(vietnam, "VN", "Lotus");
    }

    @Test
    void aStayHasAsManyFreeRoomsAsItsFullestNight() {
        free("2027-01-09", 0); // before the stay
        free("2027-01-11", 2);
        free("2027-01-12", 1);
        free("2027-01-13", 0); // the check-out day is not a night

        assertThat(only(criteria("", 2, 0, 1)).availableQuantity()).isEqualTo(1);
        assertThat(search(criteria("", 2, 0, 2))).isEmpty();
    }

    @Test
    void aStayWithoutNightlyCountsHasEveryRoomFree() {
        assertThat(only(criteria("", 3, 0, 3)).availableQuantity()).isEqualTo(3);
        assertThat(search(criteria("", 4, 0, 4))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"-,-,true", "2027-01-10,2027-01-12,true", "2027-01-11,-,false",
            "-,2027-01-11,false"})
    void everyNightMustBeInsideTheSaleWindow(LocalDate from, LocalDate until, boolean found) {
        vietnam.update("UPDATE search_listing SET available_from = ?, available_until = ?", from, until);

        assertThat(search(criteria("", 2, 0, 1))).hasSize(found ? 1 : 0);
        assertThat(service.findRoom(route(room), STAY).listing().availableQuantity()).isEqualTo(found ? 3 : 0);
    }

    @ParameterizedTest // adults, children, rooms
    @CsvSource({"2,0,1,true", "1,1,1,true", "3,0,1,false", "3,1,2,true", "4,1,2,false", "2147483647,2147483647,3,false"})
    void theRoomsTogetherMustHaveSpaceForTheGuests(int adults, int children, int rooms, boolean found) {
        assertThat(search(criteria("", adults, children, rooms))).hasSize(found ? 1 : 0);
    }

    @Test
    void aProviderIsSummedUpFromItsMatchingRooms() {
        UUID provider = provider(room);
        UUID cheap = addRoom(vietnam, "VN", "Lotus", "HOMESTAY", "DOUBLE_BED", "AIR_CONDITIONING,KITCHEN", "");
        UUID small = addRoom(vietnam, "VN", "Lotus", "HOMESTAY", "BUNK_BED", "PETS_ALLOWED", "");
        vietnam.update("UPDATE search_listing SET provider_id = ?, logo_url = 'https://img/logo.png'", provider);
        vietnam.update("UPDATE search_listing SET price_amount = 30000000, quantity = 5 WHERE room_id = ?", cheap);
        vietnam.update("UPDATE search_listing SET price_amount = 1, capacity = 1, quantity = 9 WHERE room_id = ?", small);
        rate(provider, "4.5", 12);

        assertThat(only(criteria("", 2, 0, 1))).isEqualTo(new ProviderSummary(provider, "Lotus",
                "https://img/logo.png", "da-nang", "VN", "HOMESTAY", List.of("DOUBLE_BED", "SINGLE_TWIN_BED"),
                List.of("AIR_CONDITIONING", "FREE_WIFI", "KITCHEN"), 5, new Money(30_000_000, "VND"),
                new BigDecimal("4.50"), 12));
    }

    @Test
    void ordersByRelevanceThenNameThenRatingThenId() {
        UUID described = provider(room);
        // "Each" looks more like "beach" than the long name does, but a word in a name counts more than in a description.
        vietnam.update("UPDATE search_listing SET provider_name = 'Each', description = 'Next to the beach'");
        UUID longName = provider(addRoom(vietnam, "VN", "Beach House By The Quiet River"));
        UUID good = provider(addRoom(vietnam, "VN", "Beach House"));
        UUID best = provider(addRoom(vietnam, "VN", "Beach House"));
        UUID unrated = provider(addRoom(vietnam, "VN", "Beach House"));
        rate(good, "4.1", 3);
        rate(best, "4.9", 3);

        assertThat(search(criteria("beach", 2, 0, 1))).extracting(ProviderSummary::providerId)
                .containsExactly(best, good, unrated, longName, described);
    }

    @Test
    void theSecondDecimalDecidesTheOrderAndThePages() {
        List<UUID> byId = Stream.generate(UUID::randomUUID).limit(4).sorted(Comparator.comparing(UUID::toString)).toList();
        vietnam.update("UPDATE search_listing SET provider_id = ?", byId.getFirst()); // not rated
        for (UUID provider : byId.subList(1, 4)) {
            vietnam.update("UPDATE search_listing SET provider_id = ? WHERE room_id = ?", provider,
                    addRoom(vietnam, "VN", "Lotus"));
        }
        rate(byId.get(1), "4.55", 3); // with one decimal all three were 4.6, and the provider ID decided
        rate(byId.get(2), "4.60", 3);
        rate(byId.get(3), "4.64", 3);

        List<UUID> paged = new ArrayList<>();
        String cursor = null;
        do {
            ProviderPage page = service.findProviders(criteria("", 2, 0, 1), cursor, 1);
            page.items().forEach(provider -> paged.add(provider.providerId()));
            cursor = page.nextCursor();
        } while (cursor != null);

        assertThat(search(criteria("", 2, 0, 1))).extracting(ProviderSummary::providerId)
                .containsExactly(byId.get(3), byId.get(2), byId.get(1), byId.getFirst());
        assertThat(paged).containsExactly(byId.get(3), byId.get(2), byId.get(1), byId.getFirst());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "lotus", "lotus garden homestay"})
    void pagesNeverRepeatOrSkipAProvider(String keyword) {
        for (int i = 0; i < 11; i++) { // with equal names and ratings, so that every part of the order decides once
            UUID provider = provider(addRoom(vietnam, "VN", i % 3 == 0 ? "Lotus" : "Lotus " + i % 3));
            if (i % 2 == 0) {
                rate(provider, i % 4 == 0 ? "4.0" : "3.5", 1);
            }
        }
        SearchCriteria criteria = criteria(keyword, 2, 0, 1);
        List<ProviderSummary> all = search(criteria);

        List<ProviderSummary> paged = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>();
        String cursor = null;
        do {
            ProviderPage page = service.findProviders(criteria, cursor, 4);
            paged.addAll(page.items());
            sizes.add(page.items().size());
            cursor = page.nextCursor();
        } while (cursor != null);

        assertThat(all).hasSize(12);
        assertThat(paged).isEqualTo(all);
        assertThat(sizes).containsExactly(4, 4, 4); // the last page is full, and still the last
    }

    @Test
    void refusesACursorOfAnotherSearchOrNoCursorAtAll() {
        addRoom(vietnam, "VN", "Lotus");
        String cursor = service.findProviders(criteria("lotus", 2, 0, 1), null, 1).nextCursor();

        var filter = new ListingQuery("VN", "da-nang", "lotus", Set.of(RoomType.SINGLE_TWIN_BED), Set.of(), Set.of());
        var city = new ListingQuery("VN", "hcmc", "lotus", Set.of(), Set.of(), Set.of());
        var sameCity = criteria("lotus", 2, 0, 1).listing();
        for (SearchCriteria other : List.of(criteria("lotus", 1, 0, 1), criteria("", 2, 0, 1),
                new SearchCriteria(filter, STAY, 2, 0, 1), new SearchCriteria(city, STAY, 2, 0, 1),
                new SearchCriteria(sameCity, stay("2027-01-10", "2027-01-12"), 2, 0, 1))) {
            assertThatThrownBy(() -> service.findProviders(other, cursor, 1)).isInstanceOf(IllegalArgumentException.class);
        }
        String madeUp = new PagePosition(0, 0, new BigDecimal("1E-20000"), room).toCursor(criteria("lotus", 2, 0, 1));
        for (String broken : List.of("", "abc", "§", cursor.substring(0, 60), madeUp)) {
            assertThatThrownBy(() -> service.findProviders(criteria("lotus", 2, 0, 1), broken, 1))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "5", "4.6", "4.64"}) // 4.6: a page opened before the ratings had two decimals
    void continuesFromACursorWithAnyRatingAProviderCanHave(String rating) {
        SearchCriteria criteria = criteria("", 2, 0, 1);
        String cursor = new PagePosition(0, 0, new BigDecimal(rating), room).toCursor(criteria);

        assertThat(PagePosition.fromCursor(cursor, criteria).rating()).isEqualTo(rating);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 51})
    void refusesAWrongPageSize(int size) {
        assertThatThrownBy(() -> service.findProviders(criteria("", 2, 0, 1), null, size))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aProvidersRoomsAreTheMatchingOnesTheCheapestFirst() {
        UUID provider = provider(room);
        UUID cheap = addRoom(vietnam, "VN", "Lotus");
        UUID full = addRoom(vietnam, "VN", "Lotus");
        vietnam.update("UPDATE search_listing SET provider_id = ?", provider);
        vietnam.update("UPDATE search_listing SET price_amount = 100 WHERE room_id = ?", cheap);
        vietnam.update("UPDATE search_listing SET bookable = false WHERE room_id = ?", full);
        addRoom(vietnam, "VN", "Another provider");

        ProviderRooms found = service.findRooms(provider, criteria("", 2, 0, 1));

        assertThat(found.rooms()).extracting(RoomListing::roomId).containsExactly(cheap, room);
        assertThat(found.provider().minPricePerNight().amount()).isEqualTo(100);
    }

    @Test
    void aProviderWithoutAMatchingRoomIsKnownAndHasAnEmptyList() {
        ProviderRooms found = service.findRooms(provider(room), criteria("", 9, 0, 1));

        assertThat(found.rooms()).isEmpty();
        assertThat(found.provider().name()).isEqualTo("Lotus");
        assertThat(found.provider().availableQuantity()).isZero();
        assertThatThrownBy(() -> service.findRooms(UUID.randomUUID(), criteria("", 2, 0, 1)))
                .isInstanceOf(UnknownProviderException.class);
    }

    @Test
    void aProviderOfAnotherCityOrWithoutAFullProfileIsNotFound() {
        UUID provider = provider(room);
        for (String change : List.of("city_code = 'hanoi'", "city_code = 'da-nang', provider_category = NULL",
                "provider_category = 'HOTEL', provider_name = NULL")) {
            vietnam.update("UPDATE search_listing SET " + change);

            assertThat(search(criteria("", 2, 0, 1))).isEmpty();
            assertThatThrownBy(() -> service.findRooms(provider, criteria("", 2, 0, 1))).as(change)
                    .isInstanceOf(UnknownProviderException.class);
        }
    }

    @Test
    void aRoomHasItsDetailsEvenWithoutAProviderProfileOrAFreeNight() {
        vietnam.update("""
                UPDATE search_listing SET provider_name = NULL, provider_category = NULL, branch_address = '1 Bach Dang',
                    images = '{https://img/1.jpg}'""");
        free("2027-01-11", 0);

        RoomDetail found = service.findRoom(route(room), STAY);

        assertThat(found).isEqualTo(new RoomDetail(new RoomListing(room, found.listing().branchId(), "Garden room",
                "SINGLE_TWIN_BED", 2, 0, new Money(45_000_000, "VND"), List.of("https://img/1.jpg"),
                List.of("FREE_WIFI", "KITCHEN")), provider(room), "Gần biển Mỹ Khê", "1 Bach Dang"));
    }

    @Test
    void anUnknownOrArchivedRoomIsNotFound() {
        assertThatThrownBy(() -> service.findRoom(UUID.randomUUID(), STAY)).isInstanceOf(UnknownRoomException.class);

        route(room);
        vietnam.update("DELETE FROM search_listing");
        assertThatThrownBy(() -> service.findRoom(room, STAY)).isInstanceOf(UnknownRoomException.class);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"2027-01-10,2027-01-10", "2027-01-10,2027-01-09", "2027-01-10,2027-02-10",
            "-,2027-01-10", "2027-01-10,-", "9999-12-31,+10000-01-01", "0000-01-01,0000-01-02"})
    void refusesWrongDates(LocalDate checkIn, LocalDate checkOut) {
        assertThat(stay("2027-01-10", "2027-02-09")).isNotNull(); // 30 nights
        assertThatThrownBy(() -> new Stay(checkIn, checkOut)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest // adults, children, rooms
    @CsvSource({"0,2,1", "1,-1,1", "2,0,0", "2,1,4"})
    void refusesWrongGuestsOrRooms(int adults, int children, int rooms) {
        assertThatThrownBy(() -> criteria("", adults, children, rooms)).isInstanceOf(IllegalArgumentException.class);
    }

    private List<ProviderSummary> search(SearchCriteria criteria) {
        return service.findProviders(criteria, null, 50).items();
    }

    private ProviderSummary only(SearchCriteria criteria) {
        List<ProviderSummary> found = search(criteria);
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    private static SearchCriteria criteria(String keyword, int adults, int children, int rooms) {
        return new SearchCriteria(new ListingQuery("VN", "da-nang", keyword, Set.of(), Set.of(), Set.of()), STAY,
                adults, children, rooms);
    }

    private static Stay stay(String checkIn, String checkOut) {
        return new Stay(LocalDate.parse(checkIn), LocalDate.parse(checkOut));
    }

    private void free(String night, int rooms) {
        vietnam.update("INSERT INTO search_availability VALUES (?, ?::date, ?)", room, night, rooms);
    }

    private void rate(UUID provider, String rating, int count) {
        vietnam.update("INSERT INTO search_provider_rating VALUES (?, ?::numeric, ?, now())", provider, rating, count);
    }

    private UUID provider(UUID roomId) {
        return vietnam.queryForObject("SELECT provider_id FROM search_listing WHERE room_id = ?", UUID.class, roomId);
    }

    private static UUID route(UUID roomId) {
        DATABASES.directory().update("INSERT INTO room_route (room_id, country_code) VALUES (?, 'VN') "
                + "ON CONFLICT DO NOTHING", roomId);
        return roomId;
    }
}
