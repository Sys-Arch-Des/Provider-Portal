package com.roomscanner.pp.search.request;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** The Guest view's requests, with the fields of the web app's types.ts. What matches is in SearchServiceTest. */
class SearchControllerTest extends SearchDatabasesTestSupport {

    private record Answer(int status, JsonNode body) {
        String error() {
            return body.at("/error/code").asText();
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DATES = "checkIn=2027-01-10&checkOut=2027-01-12";
    private static final String CRITERIA = "country=VN&city=da-nang&adults=2&" + DATES;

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
    void providersAreReturnedAsInPp01() throws Exception {
        Answer answer = ask("providers?children=0&rooms=1&q=garden&categories=HOTEL,HOMESTAY"
                + "&roomTypes=SINGLE_TWIN_BED&amenities=FREE_WIFI,PRIVATE_BATHROOM&" + CRITERIA);

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo(JSON.readTree("""
                {"items":[{"providerId":"%s","name":"Lotus","logoUrl":null,"city":"da-nang","country":"VN",
                 "category":"HOMESTAY","roomTypes":["SINGLE_TWIN_BED"],"amenities":["FREE_WIFI","KITCHEN"],
                 "availableQuantity":3,"minPricePerNight":{"amount":45000000,"currency":"VND"},"overallRating":null,
                 "ratingCount":0}],"nextCursor":null}""".formatted(provider)));
        assertThat(ask("providers?categories=HOTEL&" + CRITERIA).body().path("items")).isEmpty();
    }

    @Test
    void theNextPageGoesOnWithTheCursor() throws Exception {
        addRoom(vietnam, "VN", "Lotus");
        JsonNode first = ask("providers?limit=1&" + CRITERIA).body();
        JsonNode second = ask("providers?limit=1&cursor=" + first.path("nextCursor").asText() + "&" + CRITERIA).body();

        assertThat(second.path("items")).hasSize(1).isNotEqualTo(first.path("items"));
        assertThat(second.path("nextCursor").isNull()).isTrue();
    }

    @Test
    void aProvidersRoomsAreReturnedAsInPp02() throws Exception {
        Answer answer = ask("providers/" + provider + "/rooms?" + CRITERIA);

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body().at("/provider/name").asText()).isEqualTo("Lotus");
        assertThat(answer.body().path("rooms")).hasSize(1);
        assertThat(answer.body().at("/rooms/0/roomId").asText()).isEqualTo(room.toString());
        assertThat(answer.body().at("/rooms/0/pricePerNight/amount").asLong()).isEqualTo(45000000);
    }

    @Test
    void aRoomHasThePropertysNameAndRating() throws Exception {
        vietnam.update("""
                INSERT INTO search_provider_rating (provider_id, overall_rating, rating_count, refreshed_at)
                VALUES (?, 4.6, 212, now())
                """, provider);

        Answer answer = ask("rooms/" + room + "?" + DATES);

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo(JSON.readTree("""
                {"roomId":"%s","branchId":"%s","name":"Garden room","roomType":"SINGLE_TWIN_BED","capacity":2,
                 "availableQuantity":3,"pricePerNight":{"amount":45000000,"currency":"VND"},"images":[],
                 "amenities":["FREE_WIFI","KITCHEN"],"providerId":"%s","description":"Gần biển Mỹ Khê",
                 "branchAddress":null,"providerName":"Lotus","overallRating":4.6,"ratingCount":212}
                """.formatted(room, answer.body().path("branchId").asText(), provider)));
    }

    @Test
    void aRoomOpensWithoutAProfileOrAReview() throws Exception {
        vietnam.update("UPDATE search_listing SET provider_name = NULL");

        Answer answer = ask("rooms/" + room + "?" + DATES);

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body().get("providerName").isNull()).isTrue();
        assertThat(answer.body().get("overallRating").isNull()).isTrue();
        assertThat(answer.body().get("ratingCount").asInt(-1)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"p-1", "7b0f9c1e-3a52-4a86-9d5c-2f1f6f0b7a11"})
    void anUnknownIdIsNotFound(String id) throws Exception {
        assertError(ask("providers/" + id + "/rooms?" + CRITERIA), 404, "PROVIDER_NOT_FOUND");
        assertError(ask("rooms/" + id + "?" + DATES), 404, "ROOM_NOT_FOUND");
    }

    @ParameterizedTest // each replaces a value of the criteria, or adds one
    @ValueSource(strings = {"country=TH", "country=", "city=", "checkIn=10/01/2027", "checkIn=1/10/27", "checkIn=",
            "checkOut=2027-01-10", "adults=0", "adults=two", "adults=", "rooms=3", "categories=CASTLE", "limit=51", "cursor=abc"})
    void wrongCriteriaAreRefused(String wrong) throws Exception {
        String name = wrong.substring(0, wrong.indexOf('=') + 1);
        String others = CRITERIA.replaceAll("(^|&)" + name + "[^&]*", "");

        assertError(ask("providers?" + wrong + "&" + others.replaceFirst("^&", "")), 400, "VALIDATION_ERROR");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "checkIn=2027-01-10", "checkIn=today&checkOut=2027-01-12",
            "checkIn=1/10/27&checkOut=2027-01-12", "checkIn=2027-01-12&checkOut=2027-01-10"})
    void aRoomNeedsValidDates(String dates) throws Exception {
        assertError(ask("rooms/" + room + "?" + dates), 400, "VALIDATION_ERROR");
    }

    @Test
    void aDatabaseThatIsDownIsNeverAnEmptyResult() throws Exception {
        var down = new Connection("jdbc:postgresql://localhost:1/search", "a", "b");
        try (var databases = new SearchDatabases(new SearchDatabaseProperties(
                properties().directory(), Map.of("VN", down)))) {
            var router = new SearchShardRouter(databases);
            for (String path : new String[] {"providers?" + CRITERIA, "providers/" + provider + "/rooms?" + CRITERIA,
                    "rooms/" + room + "?" + DATES}) {
                Answer answer = ask(router, path);
                assertError(answer, 503, "TEMPORARILY_UNAVAILABLE");
                assertThat(answer.body().at("/error/retryable").asBoolean()).isTrue();
            }
        }
    }

    @Test
    void aDatabaseThatFailsWhileTheServiceRunsIsNeverAnEmptyResult() throws Exception {
        vietnam.execute("ALTER TABLE search_listing RENAME TO search_listing_gone");
        try {
            for (String path : new String[] {"providers?" + CRITERIA, "providers/" + provider + "/rooms?" + CRITERIA,
                    "rooms/" + room + "?" + DATES}) {
                assertError(ask(path), 503, "TEMPORARILY_UNAVAILABLE");
            }
        } finally {
            vietnam.execute("ALTER TABLE search_listing_gone RENAME TO search_listing");
        }
    }

    private static void assertError(Answer answer, int status, String code) {
        assertThat(answer.status()).isEqualTo(status);
        assertThat(answer.error()).isEqualTo(code);
        assertThat(answer.body().at("/error/message").asText()).isNotBlank();
    }

    private static Answer ask(String path) throws Exception {
        return ask(ROUTER, path);
    }

    private static Answer ask(SearchShardRouter router, String path) throws Exception {
        var controller = new SearchController(new SearchService(new SearchRepository(router)));
        var http = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new ApiExceptionHandler())
                .defaultResponseCharacterEncoding(StandardCharsets.UTF_8).build();
        var response = http.perform(get(URI.create("/api/v1/search/" + path))).andReturn().getResponse();
        return new Answer(response.getStatus(), JSON.readTree(response.getContentAsString()));
    }
}
