package com.roomscanner.pp.booking.shard;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties("booking.databases")
public record BookingDatabaseProperties(Connection directory, List<ShardConnection> shards, Pool pool) {

    public BookingDatabaseProperties(Connection directory, List<ShardConnection> shards) {
        this(directory, shards, null);
    }

    @ConstructorBinding
    public BookingDatabaseProperties {
        Objects.requireNonNull(directory, "booking.databases.directory is required");
        if (shards == null || shards.isEmpty()) {
            throw new IllegalArgumentException("booking.databases.shards needs at least one shard");
        }
        Set<Integer> ids = new HashSet<>();
        for (ShardConnection shard : shards) {
            if (!ids.add(shard.id())) {
                throw new IllegalArgumentException("booking.databases.shards has shard id " + shard.id() + " twice");
            }
        }
        pool = pool == null ? Pool.DEFAULT : pool;
    }

    /**
     * Settings of every connection pool. Both waits are short, so a stuck database is reported within CP's 5 s (D1):
     * {@code connectionTimeout} for a free connection, {@code socketTimeout} for the database's answer to a statement.
     */
    public record Pool(int maxSize, Duration connectionTimeout, Duration socketTimeout) {

        static final Pool DEFAULT = new Pool(5, Duration.ofSeconds(1), Duration.ofSeconds(2));

        public Pool {
            if (maxSize < 1) {
                throw new IllegalArgumentException("booking.databases.pool.max-size must be at least 1");
            }
            Objects.requireNonNull(connectionTimeout, "booking.databases.pool.connection-timeout");
            if (connectionTimeout.compareTo(Duration.ofMillis(250)) < 0) {
                throw new IllegalArgumentException("booking.databases.pool.connection-timeout must be at least 250 ms");
            }
            Objects.requireNonNull(socketTimeout, "booking.databases.pool.socket-timeout");
            if (socketTimeout.toSeconds() < 1) { // the driver counts whole seconds, and 0 means no limit
                throw new IllegalArgumentException("booking.databases.pool.socket-timeout must be at least 1 s");
            }
        }
    }

    public record Connection(String url, String username, String password) {

        @Override
        public String toString() {
            return "Connection[url=" + url + ", username=" + username + ", password=***]";
        }
    }

    public record ShardConnection(int id, String url, String username, String password) {

        Connection connection() {
            return new Connection(url, username, password);
        }

        @Override
        public String toString() {
            return "ShardConnection[id=" + id + ", url=" + url + ", username=" + username + ", password=***]";
        }
    }
}
