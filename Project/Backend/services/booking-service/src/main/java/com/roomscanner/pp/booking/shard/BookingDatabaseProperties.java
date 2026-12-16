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

    /** Settings of every connection pool. The wait for a connection stays below the 5 s reply timeout (decision D1). */
    public record Pool(int maxSize, Duration connectionTimeout) {

        static final Pool DEFAULT = new Pool(5, Duration.ofSeconds(5));

        public Pool {
            if (maxSize < 1) {
                throw new IllegalArgumentException("booking.databases.pool.max-size must be at least 1");
            }
            Objects.requireNonNull(connectionTimeout, "booking.databases.pool.connection-timeout");
            if (connectionTimeout.compareTo(Duration.ofMillis(250)) < 0) {
                throw new IllegalArgumentException("booking.databases.pool.connection-timeout must be at least 250 ms");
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
