package com.roomscanner.pp.booking.shard;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("booking.databases")
public record BookingDatabaseProperties(Connection directory, List<ShardConnection> shards) {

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
