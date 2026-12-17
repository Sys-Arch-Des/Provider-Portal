package com.roomscanner.pp.booking;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import com.roomscanner.pp.booking.shard.BookingDatabaseProperties;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties.Connection;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties.ShardConnection;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * One PostgreSQL container holding the directory and two shard databases, migrated once per JVM.
 * Each test starts from empty tables.
 */
public abstract class BookingDatabasesTestSupport {

    protected static final ShardId SHARD_1 = ShardId.of(1);
    protected static final ShardId SHARD_2 = ShardId.of(2);

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static final List<String> DATABASES = List.of("booking_directory", "booking_shard_1", "booking_shard_2");

    protected static final BookingDatabases DATABASES_UNDER_TEST = startDatabases();

    protected static BookingDatabaseProperties properties() {
        return new BookingDatabaseProperties(
                connection("booking_directory"),
                List.of(shard(1, "booking_shard_1"), shard(2, "booking_shard_2")));
    }

    protected static void emptyAllTables() {
        truncate(DATABASES_UNDER_TEST.directory(),
                "room_event_failure, customer_booking_index, command_dispatch, order_locator, booking_locator, room_locator, "
                        + "branch_shard_map");
        for (ShardId shard : DATABASES_UNDER_TEST.shardIds()) {
            truncate(DATABASES_UNDER_TEST.shard(shard),
                    "cancellation_command, booking_status_history, payment_operation, payment, "
                            + "order_decision, booking, quote_hold_night, booking_quote, room_inventory_day, room_snapshot");
        }
    }

    private static BookingDatabases startDatabases() {
        POSTGRES.start();
        createDatabases();
        return new BookingDatabases(properties());
    }

    private static void createDatabases() {
        try (java.sql.Connection admin = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = admin.createStatement()) {
            for (String database : DATABASES) {
                statement.execute("CREATE DATABASE " + database);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create the test databases", e);
        }
    }

    /** A new database in the same container that already holds a table, as if another library had been there first. */
    protected static Connection databaseWithAnExistingTable(String database, String createTableSql) {
        try (java.sql.Connection admin = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create " + database, e);
        }
        Connection connection = connection(database);
        try (java.sql.Connection conn = DriverManager.getConnection(
                connection.url(), connection.username(), connection.password());
             Statement statement = conn.createStatement()) {
            statement.execute(createTableSql);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not prepare " + database, e);
        }
        return connection;
    }

    private static ShardConnection shard(int id, String database) {
        Connection connection = connection(database);
        return new ShardConnection(id, connection.url(), connection.username(), connection.password());
    }

    private static Connection connection(String database) {
        String url = "jdbc:postgresql://%s:%d/%s".formatted(
                POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), database);
        return new Connection(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void truncate(JdbcTemplate database, String tables) {
        database.execute("TRUNCATE " + tables + " CASCADE");
    }
}
