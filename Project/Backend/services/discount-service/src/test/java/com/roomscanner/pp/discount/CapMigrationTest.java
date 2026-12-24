package com.roomscanner.pp.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V3 (D23, at most 90 %) on rows written before it: migrates a real PostgreSQL to V2, seeds packages, then runs V3.
 * Plain Flyway, no Spring context, so the seed can use the V2 schema.
 */
@Testcontainers
class CapMigrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private final UUID provider = UUID.randomUUID();

    @Test
    void v3LowersDraftsEndsRunningPackagesAndKeepsEndedOnes() {
        DataSource dataSource = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        flyway(dataSource).target("2").load().migrate();

        UUID draft95 = insert(jdbc, "DRAFT", "95");
        UUID running95 = insert(jdbc, "ACTIVE", "95");
        UUID running9001 = insert(jdbc, "ACTIVE", "90.01");
        UUID running90 = insert(jdbc, "ACTIVE", "90");
        UUID ended100 = insert(jdbc, "CANCELLED", "100");
        UUID roomOf95 = assign(jdbc, running95);
        UUID roomOf90 = assign(jdbc, running90);

        flyway(dataSource).load().migrate();

        assertThat(status(jdbc, draft95)).isEqualTo("DRAFT");
        assertThat(percent(jdbc, draft95)).isEqualByComparingTo("90");

        assertThat(status(jdbc, running95)).isEqualTo("CANCELLED");
        assertThat(percent(jdbc, running95)).isEqualByComparingTo("95");
        assertThat(jdbc.queryForObject(
                "SELECT cancelled_at IS NOT NULL FROM discount_package WHERE package_id = ?", Boolean.class, running95))
                .isTrue();
        assertThat(status(jdbc, running9001)).isEqualTo("CANCELLED");
        assertThat(rooms(jdbc, roomOf95)).isZero();

        assertThat(status(jdbc, running90)).isEqualTo("ACTIVE");
        assertThat(rooms(jdbc, roomOf90)).isOne();
        assertThat(status(jdbc, ended100)).isEqualTo("CANCELLED");
        assertThat(percent(jdbc, ended100)).isEqualByComparingTo("100");

        // Running Flyway again changes nothing, and the new check refuses a running package above 90 %.
        assertThat(flyway(dataSource).load().migrate().migrationsExecuted).isZero();
        assertThatThrownBy(() -> insert(jdbc, "ACTIVE", "90.01")).isInstanceOf(DataIntegrityViolationException.class);
    }

    private static org.flywaydb.core.api.configuration.FluentConfiguration flyway(DataSource dataSource) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
    }

    private UUID insert(JdbcTemplate jdbc, String status, String percent) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO discount_package (package_id, provider_id, name, discount_percent, status, cancelled_at)"
                        + " VALUES (?, ?, ?, ?, ?, CASE WHEN ? = 'CANCELLED' THEN now() END)",
                id, provider, status + " " + percent, new BigDecimal(percent), status, status);
        return id;
    }

    private UUID assign(JdbcTemplate jdbc, UUID packageId) {
        UUID room = UUID.randomUUID();
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)", room, packageId, provider);
        return room;
    }

    private static String status(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("SELECT status FROM discount_package WHERE package_id = ?", String.class, id);
    }

    private static BigDecimal percent(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("SELECT discount_percent FROM discount_package WHERE package_id = ?", BigDecimal.class, id);
    }

    private static int rooms(JdbcTemplate jdbc, UUID room) {
        return jdbc.queryForObject("SELECT count(*) FROM room_policy WHERE room_id = ?", Integer.class, room);
    }
}
