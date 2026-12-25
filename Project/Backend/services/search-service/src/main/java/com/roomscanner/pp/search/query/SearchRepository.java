package com.roomscanner.pp.search.query;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.roomscanner.pp.search.shard.SearchShardRouter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Finds the rooms that match a keyword and filters, in the database of the query's country only. */
@Repository
public class SearchRepository {

    private final SearchShardRouter router;

    public SearchRepository(SearchShardRouter router) {
        this.router = router;
    }

    /**
     * The rooms that match the keyword and every filter group; inside a group any value will do (contract §3.1).
     * A room that is not bookable has no free night, so it never matches. Dates, guests, order and pages are not applied here (M2-36).
     */
    public List<UUID> findRooms(ListingQuery query) {
        JdbcTemplate database = router.forCountry(query.country());
        MapSqlParameterSource params = new MapSqlParameterSource("city", query.city());
        List<String> conditions = new ArrayList<>(List.of("city_code = :city", "bookable"));
        if (!query.roomTypes().isEmpty()) {
            conditions.add("room_type = ANY (:roomTypes)");
            params.addValue("roomTypes", codes(query.roomTypes()));
        }
        if (!query.categories().isEmpty()) {
            conditions.add("provider_category = ANY (:categories)");
            params.addValue("categories", codes(query.categories()));
        }
        if (!query.amenities().isEmpty()) {
            conditions.add("amenities && :amenities::text[]");
            params.addValue("amenities", codes(query.amenities()));
        }
        if (!query.keyword().isEmpty()) {
            conditions.add(keywordCondition(database, query.keyword(), params));
        }
        return new NamedParameterJdbcTemplate(database).queryForList(
                "SELECT room_id FROM search_listing WHERE " + String.join(" AND ", conditions)
                        + " ORDER BY provider_id, room_id", params, UUID.class);
    }

    /**
     * Three ways to match: the whole keyword is part of the property's name; every word of it is in the name; or the
     * room has everything the keyword asks for. The second finds a resort called "Nikko Saigon Hotel" by "nikko hotel".
     */
    private static String keywordCondition(JdbcTemplate database, String keyword, MapSqlParameterSource params) {
        // The database cleans the keyword with the functions that cleaned the stored text, so the two always agree.
        String[] cleaned = database.queryForObject("SELECT search_plain(?), search_words(?)",
                (row, index) -> new String[] {row.getString(1), row.getString(2)}, keyword, keyword);
        List<String> ways = new ArrayList<>(List.of("provider_name_norm LIKE :namePart"));
        params.addValue("namePart", "%" + cleaned[0].replaceAll("([\\\\%_])", "\\\\$1") + "%");

        if (cleaned[1].isEmpty()) { // only punctuation, which a name may contain
            return ways.getFirst();
        }
        ways.add("search_vector @@ to_tsquery('simple', :nameWords)");
        params.addValue("nameWords", allWords(List.of(cleaned[1].split(" ")), "A")); // weight A is the property's name

        KeywordPhrases phrases = KeywordPhrases.of(cleaned[1]);
        List<String> asked = new ArrayList<>();
        if (!phrases.roomTypes().isEmpty()) {
            asked.add("room_type = ANY (:askedTypes)");
            params.addValue("askedTypes", codes(phrases.roomTypes()));
        }
        if (!phrases.categories().isEmpty()) {
            asked.add("provider_category = ANY (:askedCategories)");
            params.addValue("askedCategories", codes(phrases.categories()));
        }
        if (!phrases.amenities().isEmpty()) {
            asked.add("amenities @> :askedAmenities::text[]"); // "free wifi private bathroom" asks for both
            params.addValue("askedAmenities", codes(phrases.amenities()));
        }
        if (!phrases.words().isEmpty()) {
            asked.add("search_vector @@ to_tsquery('simple', :words)");
            params.addValue("words", allWords(phrases.words(), ""));
        }
        ways.add("(" + String.join(" AND ", asked) + ")");
        return "(" + String.join(" OR ", ways) + ")";
    }

    /** Every word must be there. The last one may still be unfinished, so its beginning is enough. */
    private static String allWords(List<String> words, String weight) {
        // search_words removed every quote and backslash, so quoting the words is safe.
        String inWeight = weight.isEmpty() ? "" : ":" + weight;
        String all = words.stream().map(word -> "'" + word + "'" + inWeight).collect(Collectors.joining(" & "));
        return all + (weight.isEmpty() ? ":*" : "*");
    }

    private static String[] codes(Set<? extends Enum<?>> values) {
        return values.stream().map(Enum::name).toArray(String[]::new);
    }
}
