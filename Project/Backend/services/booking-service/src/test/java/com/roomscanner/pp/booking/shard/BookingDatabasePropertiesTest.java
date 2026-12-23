package com.roomscanner.pp.booking.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;

import com.roomscanner.pp.booking.shard.BookingDatabaseProperties.Connection;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties.Pool;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties.ShardConnection;
import org.junit.jupiter.api.Test;

class BookingDatabasePropertiesTest {

    private static final Connection DIRECTORY = new Connection("jdbc:postgresql://dir/db", "booking", "secret");

    @Test
    void aShardIdUsedTwiceIsRejected() {
        List<ShardConnection> shards = List.of(shard(1), shard(1));

        assertThatThrownBy(() -> new BookingDatabaseProperties(DIRECTORY, shards))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("shard id 1 twice");
    }

    @Test
    void theDirectoryIsRequired() {
        assertThatThrownBy(() -> new BookingDatabaseProperties(null, List.of(shard(1))))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("directory");
    }

    @Test
    void passwordsNeverAppearWhenPrinted() {
        BookingDatabaseProperties properties = new BookingDatabaseProperties(DIRECTORY, List.of(shard(1)));

        assertThat(properties.toString()).doesNotContain("secret").contains("password=***");
    }

    @Test
    void thePoolDefaultsToFiveConnectionsAndShortWaits() {
        BookingDatabaseProperties properties = new BookingDatabaseProperties(DIRECTORY, List.of(shard(1)));

        assertThat(properties.pool().maxSize()).isEqualTo(5);
        assertThat(properties.pool().connectionTimeout()).isEqualTo(Duration.ofSeconds(1));
        assertThat(properties.pool().socketTimeout()).isEqualTo(Duration.ofSeconds(2));
    }

    @Test
    void anEmptyPoolOrATooShortWaitIsRejected() {
        assertThatThrownBy(() -> new Pool(0, Duration.ofSeconds(1), Duration.ofSeconds(2))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Pool(5, Duration.ofMillis(100), Duration.ofSeconds(2))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Pool(5, Duration.ofSeconds(1), Duration.ofMillis(900))).isInstanceOf(IllegalArgumentException.class);
    }

    private static ShardConnection shard(int id) {
        return new ShardConnection(id, "jdbc:postgresql://shard-" + id + "/db", "booking", "secret");
    }
}
