package com.roomscanner.pp.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"eureka.client.enabled=false", "event.responder.enabled=false"})
@Testcontainers
@Sql(scripts = "/v2_event_schema.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS)
class EventSchemaTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    JdbcTemplate jdbc;

    private static final String CORRELATION_ID = "fav-f-1";
    private static final String FAVORITE_ID = "f-1";
    private static final String EVENT_ID = "e-1";
    private static final String EVENT_CITY = "hcmc";
    private static final String EVENT_NAME = "Example City Festival";
    private static final String REQUEST_TOPIC = "rs.cp.event.favorite.request";
    private static final String RESPONSE_TOPIC = "rs.cp.event.favorite.response";
    private static final String COUNTRY_CODE = "VN";
    private static final String SEARCH_LINK = "/search?country=VN&city=hcmc";
    private static final Timestamp STARTS_AT = Timestamp.from(Instant.parse("2027-03-20T01:00:00Z"));
    private static final Timestamp ENDS_AT = Timestamp.from(Instant.parse("2027-03-21T15:00:00Z"));
    private static final Timestamp RECEIVED_AT = Timestamp.from(Instant.parse("2027-01-20T01:00:00Z"));
    private static final Timestamp PUBLISHED_AT = Timestamp.from(Instant.parse("2027-01-20T01:00:01Z"));

    private static final String TWO_PROVIDERS_JSON = """
            [
              {
                "providerId": "p-1",
                "name": "Example Hotel",
                "category": "HOTEL",
                "logoUrl": "https://example.com/p-1.webp",
                "pricePerNight": { "amount": 8500, "currency": "USD" },
                "overallRating": 4.6
              },
              {
                "providerId": "p-2",
                "name": "Example Homestay",
                "category": "HOMESTAY",
                "logoUrl": null,
                "pricePerNight": { "amount": 7000, "currency": "USD" },
                "overallRating": 4.4
              }
            ]
            """;

    private static final String THREE_PROVIDERS_JSON = """
            [
              {
                "providerId": "p-1",
                "name": "Example Hotel",
                "category": "HOTEL",
                "logoUrl": "https://example.com/p-1.webp",
                "pricePerNight": { "amount": 8500, "currency": "USD" },
                "overallRating": 4.6
              },
              {
                "providerId": "p-2",
                "name": "Example Homestay",
                "category": "HOMESTAY",
                "logoUrl": null,
                "pricePerNight": { "amount": 7000, "currency": "USD" },
                "overallRating": 4.4
              },
              {
                "providerId": "p-3",
                "name": "Example Resort",
                "category": "RESORT",
                "logoUrl": null,
                "pricePerNight": { "amount": 9000, "currency": "USD" },
                "overallRating": 4.2
              }
            ]
            """;

    @BeforeEach
    void cleanTables() {
        jdbc.update("DELETE FROM event_message");
        jdbc.update("DELETE FROM event_request");
    }

    @Test
    void contractExampleIsStored() {
        insertRequest(CORRELATION_ID, FAVORITE_ID);
        insertMessage(CORRELATION_ID, TWO_PROVIDERS_JSON);

        Integer requestCount = jdbc.queryForObject(
                "SELECT count(*) FROM event_request WHERE correlation_id = ?", Integer.class, CORRELATION_ID);
        Integer messageCount = jdbc.queryForObject(
                "SELECT count(*) FROM event_message WHERE correlation_id = ?", Integer.class, CORRELATION_ID);
        Integer providerCount = jdbc.queryForObject(
                "SELECT jsonb_array_length(top_providers) FROM event_message WHERE correlation_id = ?",
                Integer.class,
                CORRELATION_ID);

        assertThat(requestCount).isOne();
        assertThat(messageCount).isOne();
        assertThat(providerCount).isEqualTo(2);
    }

    @Test
    void sameCorrelationIdIsRefusedTheSecondTime() {
        insertRequest(CORRELATION_ID, FAVORITE_ID);

        assertThatThrownBy(() -> insertRequest(CORRELATION_ID, "f-2"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void secondReplyIsRefused() {
        insertRequest(CORRELATION_ID, FAVORITE_ID);
        insertMessage(CORRELATION_ID, TWO_PROVIDERS_JSON);

        assertThatThrownBy(() -> insertMessage(CORRELATION_ID, TWO_PROVIDERS_JSON))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void threeProvidersAreRefused() {
        insertRequest(CORRELATION_ID, FAVORITE_ID);

        assertThatThrownBy(() -> insertMessage(CORRELATION_ID, THREE_PROVIDERS_JSON))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void insertRequest(String correlationId, String favoriteId) {
        jdbc.update(
                """
                INSERT INTO event_request (
                    correlation_id, favorite_id, event_id, event_city, event_name,
                    event_topic, city_code, country_code, event_starts_at, event_ends_at,
                    attempt, status, received_at, search_link
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 'PENDING', ?, ?)
                """,
                correlationId, favoriteId, EVENT_ID, EVENT_CITY, EVENT_NAME,
                REQUEST_TOPIC, EVENT_CITY, COUNTRY_CODE, STARTS_AT, ENDS_AT,
                RECEIVED_AT, SEARCH_LINK);
    }

    private void insertMessage(String correlationId, String topProvidersJson) {
        jdbc.update(
                """
                INSERT INTO event_message (
                    correlation_id, favorite_id, event_id, event_topic, event_name,
                    event_city, country_code, event_starts_at, event_ends_at,
                    top_providers, search_link, published_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)
                """,
                correlationId, FAVORITE_ID, EVENT_ID, RESPONSE_TOPIC, EVENT_NAME,
                EVENT_CITY, COUNTRY_CODE, STARTS_AT, ENDS_AT,
                topProvidersJson, SEARCH_LINK, PUBLISHED_AT);
    }
}
