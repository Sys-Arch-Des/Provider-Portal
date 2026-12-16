package com.roomscanner.pp.booking.shard;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties.Connection;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties.ShardConnection;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** pp-messaging adds its own tables to the booking databases, so the booking migrations must cope with them. */
class BookingDatabasesMigrationTest extends BookingDatabasesTestSupport {

    @Test
    void migratesDatabasesThatAlreadyHoldAnotherLibrarysTables() {
        Connection directory = databaseWithAnExistingTable("booking_dir_not_empty",
                "CREATE TABLE messaging_probe (id int PRIMARY KEY)");
        Connection shard = databaseWithAnExistingTable("booking_shard_not_empty",
                "CREATE TABLE messaging_probe (id int PRIMARY KEY)");
        BookingDatabaseProperties properties = new BookingDatabaseProperties(directory,
                List.of(new ShardConnection(1, shard.url(), shard.username(), shard.password())));

        try (BookingDatabases databases = new BookingDatabases(properties)) {
            assertThat(tableExists(databases.directory(), "branch_shard_map")).isTrue();
            assertThat(tableExists(databases.shard(ShardId.of(1)), "room_inventory_day")).isTrue();
            assertThat(tableExists(databases.shard(ShardId.of(1)), "messaging_probe")).isTrue();
        }
    }

    private static boolean tableExists(JdbcTemplate database, String table) {
        return Boolean.TRUE.equals(database.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = ?)", Boolean.class, table));
    }
}
