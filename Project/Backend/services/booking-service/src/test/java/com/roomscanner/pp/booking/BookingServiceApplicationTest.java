package com.roomscanner.pp.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import com.roomscanner.pp.booking.shard.BookingDatabaseProperties;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false", "eureka.client.enabled=false",
        "pp.messaging.reply-topics=",
        "spring.kafka.bootstrap-servers=localhost:1"}) // the PP-08 listener starts; never read a developer's own Kafka
class BookingServiceApplicationTest extends BookingDatabasesTestSupport {

    @Autowired
    private BookingDatabases databases;

    @Autowired
    private HealthEndpoint health;

    @Autowired
    private RequestResponder responder;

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
        assertThat(tables(databases.directory())).contains("branch_shard_map", "room_locator", "booking_locator",
                "order_locator", "command_dispatch", "customer_booking_index");
        for (ShardId shard : databases.shardIds()) {
            assertThat(tables(databases.shard(shard))).contains("room_snapshot", "room_inventory_day", "booking_quote",
                    "quote_hold_night", "booking", "order_decision", "payment", "payment_operation",
                    "booking_status_history", "cancellation_command");
        }
        assertThat(health.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    void everyShardHasTheOutboxAndInboxOfPpMessaging() {
        for (ShardId shard : databases.shardIds()) {
            assertThat(tables(databases.shard(shard))).contains("outbox_event", "inbox_message");
        }
        assertThat(tables(databases.directory())).doesNotContain("outbox_event");
    }

    @Test
    void readsTheBookingRequestTopic() {
        assertThat(responder.requestTopics()).containsExactly("rs.pp.booking.request");
    }

    private static Set<String> tables(JdbcTemplate database) {
        return new HashSet<>(database.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'", String.class));
    }
}
