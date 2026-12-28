package com.roomscanner.pp.room.shard;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V4 (Viet Tri, issue #271) on a shard that already ran V1 to V3: migrates a real PostgreSQL to V3, saves a branch
 * and a room, then runs V4. Plain Flyway, no Spring context, so the seed can use the V3 schema.
 */
class VietTriMigrationTest {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Test
    void v4AddsVietTriAndKeepsTheExistingCitiesBranchesAndRooms() {
        DataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        flyway(dataSource).target("3").load().migrate();
        String citiesBefore = cities(jdbc);
        UUID provider = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        UUID room = UUID.randomUUID();
        jdbc.update("INSERT INTO provider_snapshot (provider_id) VALUES (?)", provider);
        jdbc.update("""
                INSERT INTO branch (branch_id, provider_id, name, address_line, city_code, country_code,
                    version, created_at, updated_at)
                VALUES (?, ?, 'Lotus Riverside', '1 River Road', 'hcmc', 'VN', 1, now(), now())""", branch, provider);
        jdbc.update("""
                INSERT INTO room (room_id, branch_id, provider_id, name, description, room_type, max_guests, quantity,
                    price_per_night_minor, currency, bookable, version, created_at, updated_at)
                VALUES (?, ?, ?, 'Deluxe Double', 'River view', 'DOUBLE_BED', 2, 5, 1200000, 'VND', true, 1,
                    now(), now())""", room, branch, provider);

        assertThat(flyway(dataSource).target("4").load().migrate().migrationsExecuted).isOne();

        assertThat(jdbc.queryForMap(
                "SELECT country_code, name, timezone, currency FROM service_city WHERE city_code = 'viet-tri'"))
                .isEqualTo(Map.of("country_code", "VN", "name", "Viet Tri, Phu Tho",
                        "timezone", "Asia/Ho_Chi_Minh", "currency", "VND"));
        assertThat(cities(jdbc).replace(",viet-tri:VN:Viet Tri, Phu Tho:Asia/Ho_Chi_Minh:VND", ""))
                .isEqualTo(citiesBefore);
        assertThat(jdbc.queryForObject("SELECT city_code FROM branch WHERE branch_id = ?", String.class, branch))
                .isEqualTo("hcmc");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM room WHERE room_id = ?", Integer.class, room)).isOne();
        // Running Flyway again changes nothing.
        assertThat(flyway(dataSource).target("4").load().migrate().migrationsExecuted).isZero();
    }

    private static String cities(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
                SELECT string_agg(city_code || ':' || country_code || ':' || name || ':' || timezone || ':' || currency,
                    ',' ORDER BY city_code = 'viet-tri', city_code)
                FROM service_city""", String.class);
    }

    private static FluentConfiguration flyway(DataSource dataSource) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/shard")
                .placeholders(Map.of("shard_country", "VN"));
    }
}
