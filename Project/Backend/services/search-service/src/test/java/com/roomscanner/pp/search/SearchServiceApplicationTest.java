package com.roomscanner.pp.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import com.roomscanner.pp.search.shard.SearchDatabaseProperties;
import com.roomscanner.pp.search.shard.SearchDatabases;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false", "spring.kafka.bootstrap-servers=localhost:1"})
class SearchServiceApplicationTest extends SearchDatabasesTestSupport {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private SearchDatabases databases;

    @Autowired
    private RequestResponder responder;

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        SearchDatabaseProperties properties = properties();
        register(registry, "search.databases.directory", properties.directory());
        properties.countries().forEach((country, connection) ->
                register(registry, "search.databases.countries." + country, connection));
    }

    @Test
    void healthIsUp() {
        ResponseEntity<String> response = rest.getForEntity("/actuator/health", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void startsWithTheTwoSquadCountries() {
        assertThat(databases.countries()).containsExactlyInAnyOrder("VN", "US");
    }

    /** The whole service over HTTP, as the Gateway calls it. */
    @Test
    void theGuestViewCanSearch() {
        addRoom(ROUTER.forCountry("VN"), "VN", "Lotus");

        ResponseEntity<String> response = rest.getForEntity("/api/v1/search/providers?country=VN&city=da-nang"
                + "&checkIn=2027-01-10&checkOut=2027-01-12&adults=2&amenities=FREE_WIFI,KITCHEN", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"name\":\"Lotus\"");
    }

    @Test
    void readsOnlyTheTopicsOfTheCustomerPortalByDefault() {
        assertThat(responder.requestTopics()).containsExactlyInAnyOrder("rs.pp.search.request", "rs.pp.rooms.request");
    }
}
