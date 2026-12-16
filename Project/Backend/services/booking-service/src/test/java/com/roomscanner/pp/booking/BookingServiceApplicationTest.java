package com.roomscanner.pp.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.booking.shard.BookingDatabaseProperties;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false", "eureka.client.enabled=false"})
class BookingServiceApplicationTest extends BookingDatabasesTestSupport {

    @Autowired
    private BookingDatabases databases;

    @Autowired
    private HealthEndpoint health;

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        BookingDatabaseProperties properties = properties();
        registry.add("booking.databases.directory.url", () -> properties.directory().url());
        registry.add("booking.databases.directory.username", () -> properties.directory().username());
        registry.add("booking.databases.directory.password", () -> properties.directory().password());
        for (int i = 0; i < properties.shards().size(); i++) {
            BookingDatabaseProperties.ShardConnection shard = properties.shards().get(i);
            registry.add("booking.databases.shards[%d].id".formatted(i), shard::id);
            registry.add("booking.databases.shards[%d].url".formatted(i), shard::url);
            registry.add("booking.databases.shards[%d].username".formatted(i), shard::username);
            registry.add("booking.databases.shards[%d].password".formatted(i), shard::password);
        }
    }

    @Test
    void startsWithTwoMigratedShardsAndADirectoryAndReportsUp() {
        assertThat(databases.shardIds()).containsExactly(SHARD_1, SHARD_2);
        assertThat(bookingTables(databases.directory())).isEqualTo(6);
        for (ShardId shard : databases.shardIds()) {
            assertThat(bookingTables(databases.shard(shard))).isEqualTo(10);
        }
        assertThat(health.health().getStatus()).isEqualTo(Status.UP);
    }

    private static int bookingTables(JdbcTemplate database) {
        return database.queryForObject("""
                SELECT count(*) FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'
                """, Integer.class);
    }
}
