package com.roomscanner.pp.search.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class KeywordPhrasesTest {

    @ParameterizedTest
    @CsvSource({"single bed,SINGLE_TWIN_BED", "twin beds,SINGLE_TWIN_BED", "double bed,DOUBLE_BED", "bunk beds,BUNK_BED",
            "homestay,HOMESTAY", "hotels,HOTEL", "resort,RESORT", "motel,MOTEL_HOSTEL", "hostels,MOTEL_HOSTEL",
            "free wifi,FREE_WIFI", "private bathroom,PRIVATE_BATHROOM", "air conditioning,AIR_CONDITIONING",
            "disabled facilities,DISABLED_FACILITIES", "washing machine,WASHING_MACHINE", "pets allowed,PETS_ALLOWED"})
    void aPhraseHasOneMeaningAndTheOtherWordsStay(String phrase, String meaning) {
        KeywordPhrases phrases = KeywordPhrases.of("quiet " + phrase + " beach");

        assertThat(meanings(phrases)).containsExactly(meaning);
        assertThat(phrases.words()).containsExactly("quiet", "beach");
    }

    @ParameterizedTest
    @ValueSource(strings = {"hotelier", "minihotel", "bed", "wifi", "single double"})
    void partOfAPhraseIsOnlyAWord(String words) {
        KeywordPhrases phrases = KeywordPhrases.of(words);

        assertThat(meanings(phrases)).isEmpty();
        assertThat(phrases.words()).containsExactly(words.split(" "));
    }

    @Test
    void readsSeveralPhrasesAtOnce() {
        KeywordPhrases phrases = KeywordPhrases.of("single bed double bed free wifi homestay");

        assertThat(meanings(phrases)).containsExactlyInAnyOrder("SINGLE_TWIN_BED", "DOUBLE_BED", "FREE_WIFI", "HOMESTAY");
        assertThat(phrases.words()).isEmpty();
    }

    private static List<String> meanings(KeywordPhrases phrases) {
        List<Enum<?>> all = new ArrayList<>(phrases.roomTypes());
        all.addAll(phrases.categories());
        all.addAll(phrases.amenities());
        return all.stream().map(Enum::name).toList();
    }
}
