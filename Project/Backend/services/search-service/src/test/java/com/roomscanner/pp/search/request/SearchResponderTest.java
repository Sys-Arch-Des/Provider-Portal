package com.roomscanner.pp.search.request;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.query.SearchRepository;
import com.roomscanner.pp.search.query.SearchService;
import com.roomscanner.pp.search.shard.SearchDatabaseProperties;
import com.roomscanner.pp.search.shard.SearchDatabaseProperties.Connection;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Requests as CP writes them, without Kafka. The payloads have the fields of CP's PartnerPayloads. */
class SearchResponderTest extends SearchDatabasesTestSupport {

    private static final String CRITERIA = """
            {"country":"VN","city":"da-nang","checkIn":"2027-01-10","checkOut":"2027-01-12","adults":2,"children":0,
             "rooms":1,"q":"garden","roomTypes":["SINGLE_TWIN_BED"],"amenities":["FREE_WIFI"]}""";

    private static final String EVENT = """
            {"country":"VN","city":"da-nang","date":"2027-01-10"}""";

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final JdbcTemplate vietnam = ROUTER.forCountry("VN");
    private UUID room;
    private UUID provider;

    @BeforeEach
    void oneRoom() {
        room = addRoom(vietnam, "VN", "Lotus");
        provider = vietnam.queryForObject("SELECT provider_id FROM search_listing", UUID.class);
        DATABASES.directory().update("INSERT INTO room_route (room_id, country_code) VALUES (?, 'VN')", room);
    }

    @Test
    void pp01ReturnsAPageOfProviders() {
        JsonNode data = ask("provider.search.request", CRITERIA).path("data");

        assertThat(data).isEqualTo(json("""
                {"items":[{"providerId":"%s","name":"Lotus","logoUrl":null,"city":"da-nang","country":"VN",
                 "category":"HOMESTAY","roomTypes":["SINGLE_TWIN_BED"],"amenities":["FREE_WIFI","KITCHEN"],
                 "availableQuantity":3,"minPricePerNight":{"amount":45000000,"currency":"VND"},"overallRating":null,
                 "ratingCount":0}],"nextCursor":null}""".formatted(provider)));
    }

    @Test
    void pp01GoesOnWithTheCursorItGave() {
        addRoom(vietnam, "VN", "Lotus");
        ObjectNode request = json(CRITERIA).put("limit", 1);
        JsonNode first = ask("provider.search.request", request.toString()).path("data");
        JsonNode second = ask("provider.search.request",
                request.set("cursor", first.path("nextCursor")).toString()).path("data");

        assertThat(second.path("items")).hasSize(1).isNotEqualTo(first.path("items"));
        assertThat(second.path("nextCursor").isNull()).isTrue();
    }

    @Test
    void pp02ReturnsTheProviderAndItsRooms() {
        JsonNode data = ask("room.list.request", roomsOf(provider.toString())).path("data");

        assertThat(data.path("provider").path("name").textValue()).isEqualTo("Lotus");
        assertThat(data.path("rooms")).hasSize(1);
        JsonNode listing = data.path("rooms").get(0);
        assertThat(listing).isEqualTo(listing(listing.path("branchId")));
    }

    @Test
    void pp03ReturnsTheListingWithItsDetailsNextToIt() {
        JsonNode data = ask("room.get.request", roomWith(room.toString())).path("data");

        assertThat(data).isEqualTo(listing(data.path("branchId")).put("providerId", provider.toString())
                .put("description", "Gần biển Mỹ Khê").putNull("branchAddress"));
    }

    @Test
    void theTopProvidersHaveTheFieldsOfAnEventProvider() {
        UUID cheaper = addRoomOf(provider);
        vietnam.update("UPDATE search_listing SET price_amount = 30000000 WHERE room_id = ?", cheaper);
        vietnam.update("UPDATE search_listing SET logo_url = 'https://img/logo.webp'");
        rate(provider, "4.6");

        assertThat(ask("provider.top.request", EVENT).path("data")).isEqualTo(json("""
                {"providers":[{"providerId":"%s","name":"Lotus","category":"HOMESTAY","logoUrl":"https://img/logo.webp",
                 "pricePerNight":{"amount":30000000,"currency":"VND"},"overallRating":4.6}]}""".formatted(provider)));
    }

    @Test
    void theTopProvidersAreTheTwoBestRatedAndEqualRatingsGoByProviderId() {
        List<UUID> equal = Stream.generate(UUID::randomUUID).limit(3).sorted(Comparator.comparing(UUID::toString)).toList();
        equal.reversed().forEach(id -> {
            addRoomOf(id);
            rate(id, "4.0");
        });
        assertThat(topProviders()).containsExactlyElementsOf(equal.subList(0, 2));

        rate(provider, "4.9");
        addRoomOf(provider); // a second room does not make it appear twice
        assertThat(topProviders()).containsExactly(provider, equal.getFirst());
    }

    @Test
    void theSecondDecimalDecidesWhichProvidersAreTheTopTwo() {
        List<UUID> byId = Stream.generate(UUID::randomUUID).limit(3).sorted(Comparator.comparing(UUID::toString)).toList();
        byId.forEach(this::addRoomOf);
        rate(byId.get(0), "4.55");
        rate(byId.get(1), "4.60");
        rate(byId.get(2), "4.64");

        assertThat(topProviders()).containsExactly(byId.get(2), byId.get(1));
    }

    @Test
    void aProviderWithoutARatingComesAfterTheRatedOnesWithTheRatingNull() {
        UUID rated = UUID.randomUUID();
        addRoomOf(rated);
        rate(rated, "1.0");

        assertThat(topProviders()).containsExactly(rated, provider);
        assertThat(ask("provider.top.request", EVENT).at("/data/providers/1/overallRating").isNull()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE search_listing SET bookable = false", "DELETE FROM search_listing", // archived
            "UPDATE search_listing SET available_from = '2027-01-11'", "UPDATE search_listing SET city_code = 'hcmc'",
            "INSERT INTO search_availability SELECT room_id, '2027-01-10', 0 FROM search_listing"})
    void aProviderNeedsAFreeRoomInTheCityOnTheDayOfTheEvent(String change) {
        assertThat(topProviders()).containsExactly(provider);
        vietnam.update(change);

        assertThat(ask("provider.top.request", EVENT).path("data")).isEqualTo(json("{\"providers\":[]}"));
    }

    @Test
    void onlyTheNightOfTheDayTheEventStartsCounts() {
        vietnam.update("INSERT INTO search_availability SELECT room_id, '2027-01-11', 0 FROM search_listing");

        assertThat(topProviders()).containsExactly(provider);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"country|null", "city|null", "city|\" \"", "date|null",
            "date|\"2027-01-10T01:00:00Z\"", "date|\"2027-01-10T23:00:00\""})
    void theTopProvidersNeedACountryACityAndADate(String field, String value) {
        ObjectNode request = json(EVENT);
        request.set(field, json("{\"value\":" + value + "}").get("value"));

        assertError(ask("provider.top.request", request.toString()), "VALIDATION_ERROR", false);
    }

    @Test
    void anEventInACountryWithoutOurRoomsHasNoTopProviders() {
        assertThat(ask("provider.top.request", json(EVENT).put("country", "TH").toString()).path("data"))
                .isEqualTo(json("{\"providers\":[]}"));
    }

    @Test
    void onlyTheRequiredFieldsAreNeededAndTheCaseOfTheCodesDoesNotMatter() {
        assertThat(ask("provider.search.request", """
                {"country":"vn","city":" Da-Nang","checkIn":"2027-01-10","checkOut":"2027-01-12","adults":1}""")
                .path("data").path("items")).hasSize(1);
    }

    @ParameterizedTest // a field of the criteria and a wrong value for it
    @CsvSource(delimiter = '|', value = {"country|null", "country|\"TH\"", "city|\" \"", "city|\"\\u0000\"",
            "checkIn|null", "checkIn|\"10/01/2027\"", "checkOut|\"2027-01-10\"", "checkOut|\"2027-03-10\"",
            "adults|null", "adults|0", "children|-1", "rooms|3", "roomTypes|[\"CASTLE\"]", "amenities|[null]",
            "categories|\"HOTEL HOTEL\"", "q|\"\\u0000\"", "limit|51", "cursor|\"abc\""})
    void wrongCriteriaAreAFinalValidationError(String field, String value) {
        ObjectNode request = json(CRITERIA);
        request.set(field, json("{\"value\":" + value + "}").get("value"));

        assertError(ask("provider.search.request", request.toString()), "VALIDATION_ERROR", false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"providerId\":\"p-1\"}", "{\"criteria\":" + "{\"country\":\"VN\"}}"})
    void pp02NeedsAProviderAndCriteria(String payload) {
        assertError(ask("room.list.request", payload), "VALIDATION_ERROR", false);
        assertError(ask("room.get.request", payload), "VALIDATION_ERROR", false);
    }

    @ParameterizedTest // CP's own example uses "p-1"
    @ValueSource(strings = {"p-1", "7b0f9c1e-3a52-4a86-9d5c-2f1f6f0b7a11"})
    void anUnknownIdIsNotFound(String id) {
        assertError(ask("room.list.request", roomsOf(id)), "PROVIDER_NOT_FOUND", false);
        assertError(ask("room.get.request", roomWith(id)), "ROOM_NOT_FOUND", false);
    }

    @Test
    void aDatabaseThatIsDownIsARetryableErrorAndNeverAnEmptyResult() {
        var down = new Connection("jdbc:postgresql://localhost:1/search", "a", "b");
        try (var databases = new SearchDatabases(new SearchDatabaseProperties(
                properties().directory(), Map.of("VN", down)))) {
            var router = new SearchShardRouter(databases);

            assertError(ask(router, "provider.search.request", CRITERIA), "TEMPORARILY_UNAVAILABLE", true);
            assertError(ask(router, "provider.top.request", EVENT), "TEMPORARILY_UNAVAILABLE", true);
            assertError(ask(router, "room.get.request", roomWith(room.toString())), "TEMPORARILY_UNAVAILABLE", true);
        }

        vietnam.execute("ALTER TABLE search_listing RENAME TO away");
        try {
            assertError(ask("provider.search.request", CRITERIA), "TEMPORARILY_UNAVAILABLE", true);
        } finally {
            vietnam.execute("ALTER TABLE away RENAME TO search_listing");
        }
    }

    private UUID addRoomOf(UUID owner) {
        UUID added = addRoom(vietnam, "VN", "Lotus");
        vietnam.update("UPDATE search_listing SET provider_id = ? WHERE room_id = ?", owner, added);
        return added;
    }

    private void rate(UUID rated, String rating) {
        vietnam.update("INSERT INTO search_provider_rating VALUES (?, ?::numeric, 3, now())", rated, rating);
    }

    private List<UUID> topProviders() {
        return ask("provider.top.request", EVENT).at("/data/providers").findValuesAsText("providerId").stream()
                .map(UUID::fromString).toList();
    }

    private ObjectNode listing(JsonNode branchId) {
        return json("""
                {"roomId":"%s","branchId":%s,"name":"Garden room","roomType":"SINGLE_TWIN_BED","capacity":2,
                 "availableQuantity":3,"pricePerNight":{"amount":45000000,"currency":"VND"},"images":[],
                 "amenities":["FREE_WIFI","KITCHEN"]}""".formatted(room, branchId));
    }

    private static String roomsOf(String providerId) {
        return "{\"providerId\":\"" + providerId + "\",\"criteria\":" + CRITERIA + "}";
    }

    @Test
    void switchedOffTheTopicOfTheTopProvidersIsNotRead() {
        var responder = new RequestResponder((topic, key, json) -> CompletableFuture.completedFuture(null), codec);

        new SearchResponder(responder, codec, null, new ThreadPoolTaskExecutor(), false);

        assertThat(responder.requestTopics()).containsExactlyInAnyOrder("rs.pp.search.request", "rs.pp.rooms.request");
    }

    private static String roomWith(String roomId) {
        return "{\"roomId\":\"" + roomId + "\",\"checkIn\":\"2027-01-10\",\"checkOut\":\"2027-01-12\"}";
    }

    private static void assertError(JsonNode reply, String code, boolean retryable) {
        assertThat(reply.has("data")).isFalse();
        assertThat(reply.path("error").path("code").textValue()).isEqualTo(code);
        assertThat(reply.path("error").path("retryable").booleanValue()).isEqualTo(retryable);
        assertThat(reply.path("error").path("message").textValue()).isNotBlank();
    }

    private JsonNode ask(String type, String payload) {
        return ask(ROUTER, type, payload);
    }

    /** The reply's payload, read from the JSON that would go to Kafka. */
    private JsonNode ask(SearchShardRouter router, String type, String payload) {
        var sent = new CompletableFuture<String>();
        var responder = new RequestResponder((topic, key, json) -> {
            sent.complete(json);
            return CompletableFuture.completedFuture(null);
        }, codec);
        ThreadPoolTaskExecutor pool = new SearchRequestConfiguration().searchPool();
        pool.initialize();
        try {
            new SearchResponder(responder, codec, new SearchService(new SearchRepository(router)), pool, true);
            responder.onRecord("key", """
                    {"messageId":"m-1","type":"%s","timestamp":"2026-12-26T14:00:00Z","correlationId":"c-1",
                     "attempt":1,"payload":%s}""".formatted(type, payload)).join();
            return codec.decode(sent.join()).payload();
        } finally {
            pool.shutdown();
        }
    }

    private static ObjectNode json(String text) {
        try {
            return (ObjectNode) EnvelopeCodec.defaultMapper().readTree(text);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
