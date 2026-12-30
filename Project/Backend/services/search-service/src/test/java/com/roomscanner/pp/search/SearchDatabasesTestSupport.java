package com.roomscanner.pp.search;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.roomscanner.pp.search.shard.SearchDatabaseProperties;
import com.roomscanner.pp.search.shard.SearchDatabaseProperties.Connection;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;

/** One PostgreSQL container with the directory and the VN and US databases, migrated once per JVM. */
public abstract class SearchDatabasesTestSupport {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    protected static final SearchDatabases DATABASES = startDatabases();
    protected static final SearchShardRouter ROUTER = new SearchShardRouter(DATABASES);

    @BeforeEach
    void emptyAllTables() {
        DATABASES.directory().execute("TRUNCATE room_route, room_event_failure");
        for (String country : DATABASES.countries()) {
            ROUTER.forCountry(country)
                    .execute("TRUNCATE search_listing, search_availability, search_provider_rating, "
                            + "search_provider_profile");
        }
    }

    protected static SearchDatabaseProperties properties() {
        return new SearchDatabaseProperties(connection("search_directory"),
                Map.of("VN", connection("search_vn"), "US", connection("search_us")));
    }

    protected static Connection connection(String database) {
        String url = "jdbc:postgresql://%s:%d/%s".formatted(
                POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), database);
        return new Connection(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    protected static void register(DynamicPropertyRegistry registry, String name, Connection connection) {
        registry.add(name + ".url", connection::url);
        registry.add(name + ".username", connection::username);
        registry.add(name + ".password", connection::password);
    }

    protected static void createDatabase(String database) {
        asAdmin("CREATE DATABASE " + database);
    }

    protected static void asAdmin(String sql) {
        try (java.sql.Connection admin = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = admin.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not run " + sql, e);
        }
    }

    /** A homestay room with a single bed, free Wi-Fi and a kitchen in Da Nang. */
    protected static UUID addRoom(JdbcTemplate database, String country, String providerName) {
        return addRoom(database, country, providerName, "HOMESTAY", "SINGLE_TWIN_BED", "FREE_WIFI,KITCHEN",
                "Gần biển Mỹ Khê");
    }

    protected static UUID addRoom(JdbcTemplate database, String country, String providerName, String category,
            String roomType, String amenities, String description) {
        UUID roomId = UUID.randomUUID();
        database.update("""
                INSERT INTO search_listing (room_id, provider_id, branch_id, country_code, city_code, provider_name,
                    provider_category, room_name, room_type, amenities, price_amount, currency, quantity, capacity,
                    bookable, description, source_version)
                VALUES (?, ?, ?, ?, 'da-nang', ?, ?, 'Garden room', ?, string_to_array(?, ','), 45000000, 'VND', 3, 2,
                    true, ?, 1)
                """, roomId, UUID.randomUUID(), UUID.randomUUID(), country, providerName, category, roomType,
                amenities, description);
        return roomId;
    }

    private static SearchDatabases startDatabases() {
        POSTGRES.start();
        List.of("search_directory", "search_vn", "search_us").forEach(SearchDatabasesTestSupport::createDatabase);
        return new SearchDatabases(properties());
    }
}
