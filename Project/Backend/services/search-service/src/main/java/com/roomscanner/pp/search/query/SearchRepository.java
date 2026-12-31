package com.roomscanner.pp.search.query;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.roomscanner.pp.search.shard.SearchShardRouter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Reads the rooms that match a search, in the database of the search's country only. A provider without a name or
 * category is left out of PP-01 and PP-02, because the contract promises both.
 */
@Repository
public class SearchRepository {

    /**
     * Free rooms on the fullest night: 0 if the room is not bookable or a night is outside its sale window. A night
     * without a row in search_availability has every room free; LEAST ignores the null of a stay without any row.
     */
    private static final String AVAILABLE = """
            CASE WHEN bookable AND (available_from IS NULL OR available_from <= :checkIn)
                      AND (available_until IS NULL OR available_until >= :lastNight)
                 THEN LEAST(quantity, (SELECT min(night.available_quantity) FROM search_availability night
                                       WHERE night.room_id = search_listing.room_id
                                         AND night.stay_date BETWEEN :checkIn AND :lastNight))
                 ELSE 0 END""";

    /**
     * Groups the rooms of the query "room" by provider. The services are collected in the last step, where PostgreSQL
     * does it only for the providers of the page; doing it for every provider made a large city slow.
     */
    private static final String PROVIDERS = """
            , provider AS (
                SELECT provider_id, max(provider_name) AS name, max(logo_url) AS logo_url, max(city_code) AS city,
                       max(country_code) AS country, max(provider_category) AS category,
                       array_agg(DISTINCT room_type) AS room_types,
                       max(available) AS available, min(price_amount) AS price_amount,
                       (array_agg(currency ORDER BY price_amount))[1] AS currency,
                       max(relevance) AS relevance, max(similarity) AS similarity
                FROM room GROUP BY provider_id)
            SELECT provider.*, overall_rating, coalesce(rating_count, 0) AS rating_count,
                   coalesce(overall_rating, -1) AS rating,
                   ARRAY(SELECT DISTINCT code FROM room, unnest(room.amenities) code
                         WHERE room.provider_id = provider.provider_id ORDER BY code) AS amenities
            FROM provider LEFT JOIN search_provider_rating USING (provider_id)
            """;

    private static final RowMapper<FoundProvider> FOUND_PROVIDER = (row, index) -> {
        UUID providerId = row.getObject("provider_id", UUID.class);
        var summary = new ProviderSummary(providerId, row.getString("name"), row.getString("logo_url"),
                row.getString("city"), row.getString("country"), row.getString("category"), texts(row, "room_types"),
                texts(row, "amenities"), row.getInt("available"), price(row), row.getBigDecimal("overall_rating"),
                row.getInt("rating_count"));
        return new FoundProvider(summary, new PagePosition(row.getFloat("relevance"), row.getFloat("similarity"),
                row.getBigDecimal("rating"), providerId));
    };

    private static final RowMapper<RoomListing> ROOM = (row, index) -> new RoomListing(
            row.getObject("room_id", UUID.class), row.getObject("branch_id", UUID.class), row.getString("room_name"),
            row.getString("room_type"), row.getInt("capacity"), row.getInt("available"), price(row),
            texts(row, "images"), texts(row, "amenities"));

    private static final RowMapper<RoomDetail> ROOM_DETAIL = (row, index) -> new RoomDetail(ROOM.mapRow(row, index),
            row.getObject("provider_id", UUID.class), row.getString("description"), row.getString("branch_address"));

    private final SearchShardRouter router;

    public SearchRepository(SearchShardRouter router) {
        this.router = router;
    }

    /** @param after null for the first page */
    List<FoundProvider> findProviders(SearchCriteria criteria, PagePosition after, int limit) {
        JdbcTemplate database = router.forCountry(criteria.listing().country());
        MapSqlParameterSource params = new MapSqlParameterSource("limit", limit);
        String sql = "WITH " + matchingRooms(database, criteria, null, params) + PROVIDERS;
        if (after != null) {
            // Every value is negated except the ID, so that one comparison covers the whole order.
            sql += """
                    WHERE (-relevance, -similarity, -coalesce(overall_rating, -1), provider_id)
                        > (:relevance, :similarity, :rating, :providerId)
                    """;
            params.addValue("relevance", -after.relevance()).addValue("similarity", -after.similarity())
                    .addValue("rating", after.rating().negate()).addValue("providerId", after.providerId());
        }
        sql += "ORDER BY relevance DESC, similarity DESC, rating DESC, provider_id LIMIT :limit";
        return new NamedParameterJdbcTemplate(database).query(sql, params, FOUND_PROVIDER);
    }

    /** The provider with its matching rooms, or without a match, with all its rooms in the city and none free. */
    Optional<ProviderSummary> findProvider(UUID providerId, SearchCriteria criteria) {
        JdbcTemplate database = router.forCountry(criteria.listing().country());
        MapSqlParameterSource params = new MapSqlParameterSource();
        String matching = matchingRooms(database, criteria, providerId, params);
        String all = """
                room AS (SELECT *, 0 AS available, 0::real AS relevance, 0::real AS similarity FROM search_listing
                         WHERE city_code = :city AND provider_id = :onlyProvider
                           AND provider_name IS NOT NULL AND provider_category IS NOT NULL)""";
        var jdbc = new NamedParameterJdbcTemplate(database);
        return Stream.of(matching, all)
                .flatMap(rooms -> jdbc.query("WITH " + rooms + PROVIDERS, params, FOUND_PROVIDER).stream())
                .map(FoundProvider::summary).findFirst();
    }

    /** The provider's matching rooms, the cheapest first. */
    List<RoomListing> findRooms(UUID providerId, SearchCriteria criteria) {
        JdbcTemplate database = router.forCountry(criteria.listing().country());
        MapSqlParameterSource params = new MapSqlParameterSource();
        return new NamedParameterJdbcTemplate(database).query(
                "WITH " + matchingRooms(database, criteria, providerId, params)
                        + " SELECT * FROM room ORDER BY price_amount, room_id", params, ROOM);
    }

    Optional<RoomDetail> findRoom(UUID roomId, Stay stay) {
        return findRoom("search_listing", roomId, stay, ROOM_DETAIL);
    }

    Optional<GuestRoom> findGuestRoom(UUID roomId, Stay stay) {
        return findRoom("search_listing LEFT JOIN search_provider_rating USING (provider_id)", roomId, stay,
                (row, index) -> new GuestRoom(ROOM_DETAIL.mapRow(row, index), row.getString("provider_name"),
                        row.getBigDecimal("overall_rating"), row.getInt("rating_count"))); // no row: null and 0
    }

    private <T> Optional<T> findRoom(String tables, UUID roomId, Stay stay, RowMapper<T> mapper) {
        MapSqlParameterSource params = nights(stay).addValue("roomId", roomId);
        return new NamedParameterJdbcTemplate(router.forRoom(roomId)).query("SELECT *, " + AVAILABLE
                + " AS available FROM " + tables + " WHERE room_id = :roomId", params, mapper).stream().findFirst();
    }

    /**
     * The query "room": every room that matches the keyword and every filter group, is free on every night and has
     * space for the guests. Inside a filter group any value will do (contract §3.1).
     */
    private static String matchingRooms(JdbcTemplate database, SearchCriteria criteria, UUID onlyProvider,
            MapSqlParameterSource params) {
        ListingQuery query = criteria.listing();
        params.addValues(nights(criteria.stay()).getValues()).addValue("city", query.city())
                .addValue("rooms", criteria.rooms()).addValue("guests", criteria.guests());
        List<String> conditions = new ArrayList<>(List.of("city_code = :city", "capacity::bigint * :rooms >= :guests",
                "provider_name IS NOT NULL", "provider_category IS NOT NULL"));
        if (onlyProvider != null) {
            conditions.add("provider_id = :onlyProvider");
            params.addValue("onlyProvider", onlyProvider);
        }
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
        String relevance = "0::real";
        String similarity = "0::real";
        if (!query.keyword().isEmpty()) {
            conditions.add(keywordCondition(database, query.keyword(), params));
            relevance = "ts_rank(search_vector, to_tsquery('simple', :anyWord))";
            similarity = "similarity(provider_name_norm, :plainKeyword)";
        }
        return """
                room AS (SELECT * FROM (
                    SELECT *, %s AS available, %s AS relevance, %s AS similarity FROM search_listing WHERE %s) fitting
                WHERE available >= :rooms)""".formatted(AVAILABLE, relevance, similarity, String.join(" AND ", conditions));
    }

    private static MapSqlParameterSource nights(Stay stay) {
        return new MapSqlParameterSource("checkIn", stay.checkIn()).addValue("lastNight", stay.lastNight());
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
        params.addValue("plainKeyword", cleaned[0]);
        // For the order: the more words a room has, and the more important their place, the higher it stands.
        params.addValue("anyWord", cleaned[1].isEmpty() ? "" : "'" + cleaned[1].replace(" ", "' | '") + "':*");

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

    private static List<String> texts(ResultSet row, String column) throws SQLException {
        return List.of((String[]) row.getArray(column).getArray());
    }

    private static Money price(ResultSet row) throws SQLException {
        return new Money(row.getLong("price_amount"), row.getString("currency"));
    }

    private static String[] codes(Set<? extends Enum<?>> values) {
        return values.stream().map(Enum::name).toArray(String[]::new);
    }

    /** A provider and its place in the order. */
    record FoundProvider(ProviderSummary summary, PagePosition position) {
    }
}
