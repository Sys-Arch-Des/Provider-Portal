package com.roomscanner.pp.search.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.text.Normalizer;
import java.util.UUID;

import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class SearchSchemaTest extends SearchDatabasesTestSupport {

    private final JdbcTemplate vietnam = ROUTER.forCountry("VN");

    @ParameterizedTest
    @CsvSource({"Đà Nẵng,da nang", "ĐÀ NẴNG,da nang", "Phở Quỳnh,pho quynh", "Café Zürich,cafe zurich", "카페,카페"})
    void plainTextHasNoCaseAndNoAccents(String text, String plain) {
        assertThat(plain(text)).isEqualTo(plain);
        assertThat(plain(Normalizer.normalize(text, Normalizer.Form.NFD))).isEqualTo(plain);
    }

    @Test
    void fillsThePlainNameItself() {
        UUID roomId = addRoom(vietnam, "VN", "Khách sạn Đà Nẵng");

        assertThat(vietnam.queryForObject("SELECT provider_name_norm FROM search_listing WHERE room_id = ?",
                String.class, roomId)).isEqualTo("khach san da nang");
    }

    @ParameterizedTest // provider name, room name, room type, services, category, description
    @ValueSource(strings = {"nang", "garden", "twin & bed", "wifi", "kitchen", "homestay", "bien"})
    void searchTextHoldsEveryPartOfTheListing(String words) {
        addRoom(vietnam, "VN", "Đà Nẵng");

        assertThat(vietnam.queryForObject(
                "SELECT count(*) FROM search_listing WHERE search_vector @@ to_tsquery('simple', ?)",
                Integer.class, words)).isEqualTo(1);
    }

    @Test
    void takesARoomWhoseProviderProfileHasNotArrived() {
        UUID roomId = addRoom(vietnam, "VN", null);

        assertThat(vietnam.queryForObject("SELECT provider_name_norm IS NULL FROM search_listing WHERE room_id = ?",
                Boolean.class, roomId)).isTrue();
    }

    @Test
    void refusesARoomOfAnotherCountry() {
        assertThatThrownBy(() -> addRoom(vietnam, "US", "Lotus"))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("search_listing_country");
    }

    @Test
    void keepsASaleWindowThatIsOpenOnOneSideAndRefusesOneThatEndsBeforeItStarts() {
        UUID roomId = addRoom(vietnam, "VN", "Lotus");
        vietnam.update("UPDATE search_listing SET available_from = DATE '2027-01-13' WHERE room_id = ?", roomId);

        assertThatThrownBy(() -> vietnam.update(
                "UPDATE search_listing SET available_until = DATE '2027-01-12' WHERE room_id = ?", roomId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void removingARoomRemovesItsNights() {
        UUID roomId = addRoom(vietnam, "VN", "Lotus");
        vietnam.update("INSERT INTO search_availability VALUES (?, DATE '2027-01-13', 0)", roomId);

        vietnam.update("DELETE FROM search_listing WHERE room_id = ?", roomId);

        assertThat(vietnam.queryForObject("SELECT count(*) FROM search_availability", Integer.class)).isZero();
    }

    private String plain(String text) {
        return vietnam.queryForObject("SELECT search_plain(?)", String.class, text);
    }
}
