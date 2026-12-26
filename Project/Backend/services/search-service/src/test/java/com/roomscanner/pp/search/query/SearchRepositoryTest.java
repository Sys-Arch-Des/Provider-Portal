package com.roomscanner.pp.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.shard.UnknownCountryException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

class SearchRepositoryTest extends SearchDatabasesTestSupport {

    private final SearchRepository repository = new SearchRepository(ROUTER);
    private final JdbcTemplate vietnam = ROUTER.forCountry("VN");

    @ParameterizedTest
    @ValueSource(strings = {"da nang", "Đà Nẵng", "ĐÀ", "a nan", "  da nang  ", // part of the property's name
            "garden", "gard", "' | 'garden", "single", "twin", "wifi", "Wi-Fi", "kitchen", "homestay", "bien my khe", "biển garden"})
    void findsARoomByItsNameOrItsWords(String keyword) {
        UUID room = addRoom(vietnam, "VN", "Khách sạn Đà Nẵng");
        addRoom(vietnam, "VN", "Lotus", "HOTEL", "DOUBLE_BED", "AIR_CONDITIONING", "City view");
        vietnam.update("UPDATE search_listing SET room_name = 'Tower suite' WHERE provider_name = 'Lotus'");

        assertThat(search(keyword)).containsExactly(room);
    }

    @ParameterizedTest
    @ValueSource(strings = {"hanoi", "garden pool", "arden", "nang da", "!!!", "%", "_", "\\", "🏖"})
    void findsNothingForWordsTheRoomDoesNotHave(String keyword) {
        addRoom(vietnam, "VN", "Lotus");

        assertThat(search(keyword)).isEmpty();
    }

    @Test
    void readsPercentAndUnderscoreInANameAsTheyAre() {
        UUID room = addRoom(vietnam, "VN", "100% Beach_House");
        addRoom(vietnam, "VN", "1000 Beach House");

        assertThat(search("100% b")).containsExactly(room);
        assertThat(search("beach_h")).contains(room);
    }

    @Test
    void aPhraseMeansTheRoomItselfNotWordsInItsDescription() {
        String words = "Single bed, free Wi-Fi, homestay";
        UUID match = addRoom(vietnam, "VN", "Lotus", "HOMESTAY", "SINGLE_TWIN_BED", "FREE_WIFI", "");
        addRoom(vietnam, "VN", "Lotus", "HOTEL", "SINGLE_TWIN_BED", "FREE_WIFI", words);
        addRoom(vietnam, "VN", "Lotus", "HOMESTAY", "DOUBLE_BED", "FREE_WIFI", words);
        addRoom(vietnam, "VN", "Lotus", "HOMESTAY", "SINGLE_TWIN_BED", "KITCHEN", words);

        assertThat(search("Single Bed Free WiFi Homestay")).containsExactly(match);
        assertThat(search("lotus homestay single beds free wi-fi")).containsExactly(match);
    }

    @ParameterizedTest
    @ValueSource(strings = {"nikko hotel", "hotel nikko", "saigon hotel"})
    void aPropertyIsFoundByWordsOfItsNameEvenIfTheyArePhrases(String keyword) {
        UUID room = addRoom(vietnam, "VN", "Nikko Single Saigon Hotel", "RESORT", "DOUBLE_BED", "", "");
        addRoom(vietnam, "VN", "Lotus", "RESORT", "DOUBLE_BED", "", "Next to the Nikko Single Saigon Hotel");

        assertThat(search(keyword)).containsExactly(room);
    }

    @Test
    void servicesInAKeywordMustAllBeThere() {
        UUID both = addRoom(vietnam, "VN", "Lotus", "HOTEL", "DOUBLE_BED", "FREE_WIFI,PRIVATE_BATHROOM", "");
        addRoom(vietnam, "VN", "Lotus", "HOTEL", "DOUBLE_BED", "FREE_WIFI", "");

        assertThat(search("free wifi private bathroom")).containsExactly(both);
    }

    @Test
    void refusesAKeywordThatCannotBeSearched() {
        assertThat(search("a".repeat(200))).isEmpty();
        assertThatThrownBy(() -> search("a".repeat(201))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> search("a\0b")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anyValueInAGroupMatchesAndEveryGroupMustMatchTheSameRoom() {
        UUID hotel = addRoom(vietnam, "VN", "Lotus", "HOTEL", "DOUBLE_BED", "FREE_WIFI", "");
        UUID homestay = addRoom(vietnam, "VN", "Sen", "HOMESTAY", "DOUBLE_BED", "KITCHEN", "");
        UUID bunk = addRoom(vietnam, "VN", "Sen", "HOMESTAY", "BUNK_BED", "FREE_WIFI", "");

        assertThat(search("", Set.of(), Set.of(ProviderCategory.HOTEL, ProviderCategory.HOMESTAY), Set.of()))
                .containsExactlyInAnyOrder(hotel, homestay, bunk);
        assertThat(search("", Set.of(), Set.of(), Set.of(Amenity.FREE_WIFI, Amenity.KITCHEN)))
                .containsExactlyInAnyOrder(hotel, homestay, bunk);
        assertThat(search("", Set.of(RoomType.DOUBLE_BED), Set.of(ProviderCategory.HOMESTAY), Set.of()))
                .containsExactly(homestay);
        // Sen has a double bed and free Wi-Fi, but not in one room.
        assertThat(search("sen", Set.of(RoomType.DOUBLE_BED), Set.of(), Set.of(Amenity.FREE_WIFI))).isEmpty();
    }

    @Test
    void readsOnlyTheCityAndTheCountryOfTheQuery() {
        UUID room = addRoom(vietnam, "VN", "Lotus");
        addRoom(ROUTER.forCountry("US"), "US", "Lotus");
        UUID hanoi = addRoom(vietnam, "VN", "Lotus");
        vietnam.update("UPDATE search_listing SET city_code = 'hanoi' WHERE room_id = ?", hanoi);

        assertThat(search("lotus")).containsExactly(room);
        var japan = new ListingQuery("JP", "da-nang", "lotus", Set.of(), Set.of(), Set.of());
        assertThatThrownBy(() -> search(japan)).isInstanceOf(UnknownCountryException.class);
    }

    @Test
    void aProviderWithoutANameOrCategoryIsNotShown() {
        addRoom(vietnam, "VN", null, null, "DOUBLE_BED", "", "Quiet"); // the contract promises both

        assertThat(search("quiet")).isEmpty();
        assertThat(search("")).isEmpty();
    }

    @Test
    void aRoomThatIsNotBookableIsNeverFound() {
        UUID room = addRoom(vietnam, "VN", "Lotus");
        vietnam.update("UPDATE search_listing SET bookable = false WHERE room_id = ?", room);

        assertThat(search("lotus")).isEmpty();
        assertThat(search("")).isEmpty();
    }

    @Test
    void anArchivedRoomIsNeverFound() {
        UUID room = addRoom(vietnam, "VN", "Lotus");
        vietnam.update("DELETE FROM search_listing WHERE room_id = ?", room); // archiving removes the row

        assertThat(search("lotus")).isEmpty();
        assertThat(search("")).isEmpty();
    }

    private List<UUID> search(String keyword) {
        return search(keyword, Set.of(), Set.of(), Set.of());
    }

    private List<UUID> search(String keyword, Set<RoomType> types, Set<ProviderCategory> categories,
            Set<Amenity> amenities) {
        return search(new ListingQuery("VN", "da-nang", keyword, types, categories, amenities));
    }

    /** Every room here has its own provider, so the providers found name the rooms. */
    private List<UUID> search(ListingQuery query) {
        var stay = new Stay(LocalDate.parse("2027-01-10"), LocalDate.parse("2027-01-12"));
        return repository.findProviders(new SearchCriteria(query, stay, 2, 0, 1), null, 50).stream()
                .map(found -> vietnam.queryForObject("SELECT room_id FROM search_listing WHERE provider_id = ?",
                        UUID.class, found.summary().providerId())).toList();
    }
}
