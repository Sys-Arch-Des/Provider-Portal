package com.roomscanner.pp.room.shard;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * A migration may take longer than the 3 s a request waits for an answer (#308, point 19), both one of this service
 * and one of {@code pp-messaging}. Opens the databases without Spring, on an empty PostgreSQL.
 */
class SlowMigrationTest {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Test
    void migrationsSlowerThanARequestMayBeStillRun() {
        JdbcTemplate admin = jdbc("test");
        admin.execute("CREATE DATABASE slow_directory");
        admin.execute("CREATE DATABASE slow_shard");
        // Creating one table of each set of migrations takes 4 s. In its own schema: Flyway wants "public" empty.
        jdbc("slow_shard").execute("CREATE SCHEMA test_tools");
        jdbc("slow_shard").execute("""
                CREATE FUNCTION test_tools.slow_table() RETURNS event_trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF current_query() ~ 'CREATE TABLE (branch|outbox_event) ' THEN PERFORM pg_sleep(4); END IF;
                END $$""");
        jdbc("slow_shard").execute("""
                CREATE EVENT TRIGGER slow_table ON ddl_command_start WHEN TAG IN ('CREATE TABLE')
                EXECUTE FUNCTION test_tools.slow_table()""");

        long start = System.nanoTime();
        try (var databases = new RoomDatabases(new RoomDatabaseProperties(connection("slow_directory"), List.of(
                new RoomDatabaseProperties.Shard("VN", url("slow_shard"), POSTGRES.getUsername(),
                        POSTGRES.getPassword()))))) {
            assertThat(System.nanoTime() - start).as("both migrations were slow").isGreaterThan(8_000_000_000L);
            assertThat(new JdbcTemplate(databases.shards().get("VN")).queryForList(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'", String.class))
                    .contains("branch", "outbox_event");
        }
    }

    private static RoomDatabaseProperties.Connection connection(String database) {
        return new RoomDatabaseProperties.Connection(url(database), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static JdbcTemplate jdbc(String database) {
        return new JdbcTemplate(
                new DriverManagerDataSource(url(database), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private static String url(String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(
                POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), database);
    }
}
