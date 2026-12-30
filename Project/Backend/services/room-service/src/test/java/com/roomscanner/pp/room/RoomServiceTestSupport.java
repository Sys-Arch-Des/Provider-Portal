package com.roomscanner.pp.room;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.room.image.InMemoryImageStorage;
import com.roomscanner.pp.room.shard.RoomDatabases;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Starts the service with a directory and two shard databases in one PostgreSQL container, and a real Kafka.
 * The containers are shared by all tests. The relay's timer is off, so tests decide when events are published.
 * Room images go to {@link InMemoryImageStorage} instead of S3 storage.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"eureka.client.enabled=false", "pp.messaging.outbox.poll-interval=1h"})
@Import(InMemoryImageStorage.Config.class)
public abstract class RoomServiceTestSupport {

    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            // Spring keeps the context of every test class with its own mocks, each with three connection pools.
            .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300");
    protected static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    static {
        POSTGRES.start();
        KAFKA.start();
        try (var admin = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = admin.createStatement()) {
            for (String database : List.of("room_directory", "room_vn", "room_us")) {
                statement.execute("CREATE DATABASE " + database);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create the test databases", e);
        }
    }

    protected final UUID alice = UUID.randomUUID();
    protected final UUID bob = UUID.randomUUID();

    @Autowired
    protected TestRestTemplate rest;

    @Autowired
    private RoomDatabases databases;

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("ROOM_DIRECTORY_URL", () -> url("room_directory"));
        registry.add("ROOM_SHARD_VN_URL", () -> url("room_vn"));
        registry.add("ROOM_SHARD_US_URL", () -> url("room_us"));
        registry.add("ROOM_DB_USER", POSTGRES::getUsername);
        registry.add("ROOM_DB_PASSWORD", POSTGRES::getPassword);
        registry.add("KAFKA_BOOTSTRAP_SERVERS", KAFKA::getBootstrapServers);
    }

    @BeforeEach
    void emptyTables() {
        directory().execute("TRUNCATE room_route, branch_route");
        for (String country : List.of("VN", "US")) {
            shard(country).execute("TRUNCATE outbox_event, room_archive_request, room_archive, room_amenity, room_image, room, branch, provider_snapshot");
        }
    }

    protected JdbcTemplate directory() {
        return new JdbcTemplate(databases.directory());
    }

    /** Direct access to one shard, around the service's routing. */
    protected JdbcTemplate shard(String country) {
        return new JdbcTemplate(databases.shards().get(country));
    }

    /** Waits until a transaction on the shard is stopped by another one's lock. */
    protected void awaitBlockedTransaction(String country) {
        for (int i = 0; i < 400; i++) {
            if (shard(country).queryForObject("SELECT count(*) FROM pg_stat_activity "
                    + "WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class) > 0) {
                return;
            }
            LockSupport.parkNanos(Duration.ofMillis(25).toNanos());
        }
        throw new AssertionError("No transaction waits for a lock");
    }

    protected int count(String country, String table) {
        return shard(country).queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    protected ResponseEntity<JsonNode> get(UUID provider, String path) {
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers(provider)), JsonNode.class);
    }

    protected ResponseEntity<JsonNode> post(UUID provider, String path, Map<String, Object> body) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers(provider)), JsonNode.class);
    }

    /** {@code ifMatch} is the version the caller edited, or null to leave the header out. */
    protected ResponseEntity<JsonNode> put(UUID provider, String path, String ifMatch, Map<String, Object> body) {
        HttpHeaders headers = headers(provider);
        if (ifMatch != null) {
            headers.set(HttpHeaders.IF_MATCH, ifMatch);
        }
        return rest.exchange(path, HttpMethod.PUT, new HttpEntity<>(body, headers), JsonNode.class);
    }

    protected String createBranch(UUID provider, String cityCode) {
        return post(provider, "/api/v1/branches", branchIn(cityCode)).getBody().get("branchId").asText();
    }

    protected static String errorCode(ResponseEntity<JsonNode> response) {
        return response.getBody().at("/error/code").asText();
    }

    protected static Map<String, Object> branchIn(String cityCode) {
        return new HashMap<>(Map.of("name", "Lotus Riverside", "addressLine", "1 River Road",
                "cityCode", cityCode, "postcode", "700000", "phone", "+84 28 1234 5678"));
    }

    protected static Map<String, Object> room() {
        return new HashMap<>(Map.of("name", "Deluxe Double", "description", "River view",
                "roomType", "DOUBLE_BED", "maxGuests", 2, "quantity", 5, "pricePerNightMinor", 1_200_000,
                "amenities", List.of("KITCHEN", "FREE_WIFI")));
    }

    private static HttpHeaders headers(UUID provider) {
        HttpHeaders headers = new HttpHeaders();
        if (provider != null) {
            headers.set("X-Provider-Id", provider.toString());
        }
        return headers;
    }

    private static String url(String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(
                POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), database);
    }
}
