package com.roomscanner.pp.search.query;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a keyword asks for (PP-SEARCH-M01). Known phrases mean the room's type, category or services: "single bed free
 * wifi homestay" is not just five words that may stand anywhere in a description. The other words are searched as text.
 */
record KeywordPhrases(Set<RoomType> roomTypes, Set<ProviderCategory> categories, Set<Amenity> amenities,
        List<String> words) {

    private static final Map<Pattern, Enum<?>> PHRASES = new LinkedHashMap<>();

    static {
        phrase("(?:single|twin) beds?", RoomType.SINGLE_TWIN_BED);
        phrase("double beds?", RoomType.DOUBLE_BED);
        phrase("bunk beds?", RoomType.BUNK_BED);
        phrase("homestays?", ProviderCategory.HOMESTAY);
        phrase("hotels?", ProviderCategory.HOTEL);
        phrase("resorts?", ProviderCategory.RESORT);
        phrase("(?:motel|hostel)s?", ProviderCategory.MOTEL_HOSTEL);
        phrase("free wifi", Amenity.FREE_WIFI);
        phrase("private bathroom", Amenity.PRIVATE_BATHROOM);
        phrase("air conditioning", Amenity.AIR_CONDITIONING);
        phrase("disabled facilities", Amenity.DISABLED_FACILITIES);
        phrase("washing machine", Amenity.WASHING_MACHINE);
        phrase("pets allowed", Amenity.PETS_ALLOWED);
    }

    /** @param words the keyword as {@code search_words} in the database returns it */
    static KeywordPhrases of(String words) {
        Set<RoomType> roomTypes = EnumSet.noneOf(RoomType.class);
        Set<ProviderCategory> categories = EnumSet.noneOf(ProviderCategory.class);
        Set<Amenity> amenities = EnumSet.noneOf(Amenity.class);
        String rest = words;
        for (Map.Entry<Pattern, Enum<?>> phrase : PHRASES.entrySet()) {
            Matcher found = phrase.getKey().matcher(rest);
            if (!found.find()) {
                continue;
            }
            switch (phrase.getValue()) {
                case RoomType type -> roomTypes.add(type);
                case ProviderCategory category -> categories.add(category);
                case Amenity amenity -> amenities.add(amenity);
                default -> throw new IllegalStateException("Unexpected " + phrase.getValue());
            }
            rest = found.replaceAll(" ");
        }
        return new KeywordPhrases(roomTypes, categories, amenities,
                Arrays.stream(rest.split(" ")).filter(word -> !word.isEmpty()).toList());
    }

    private static void phrase(String words, Enum<?> meaning) {
        PHRASES.put(Pattern.compile("(?<!\\S)" + words + "(?!\\S)"), meaning);
    }
}
