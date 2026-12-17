package com.roomscanner.pp.room.shard;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The Room Directory DB and one shard per squad country. */
@ConfigurationProperties("room.databases")
public record RoomDatabaseProperties(Connection directory, List<Shard> shards) {

    public RoomDatabaseProperties {
        Objects.requireNonNull(directory, "room.databases.directory is required");
        if (shards == null || shards.isEmpty()) {
            throw new IllegalArgumentException("room.databases.shards needs at least one shard");
        }
        Set<String> countries = new HashSet<>();
        for (Shard shard : shards) {
            if (shard.country() == null || !shard.country().matches("[A-Z]{2}")) {
                throw new IllegalArgumentException("room.databases.shards has an invalid country: " + shard.country());
            }
            if (!countries.add(shard.country())) {
                throw new IllegalArgumentException("room.databases.shards has country " + shard.country() + " twice");
            }
        }
    }

    public record Connection(String url, String username, String password) {

        @Override
        public String toString() {
            return "Connection[url=" + url + ", username=" + username + ", password=***]";
        }
    }

    public record Shard(String country, String url, String username, String password) {

        Connection connection() {
            return new Connection(url, username, password);
        }

        @Override
        public String toString() {
            return "Shard[country=" + country + ", url=" + url + ", username=" + username + ", password=***]";
        }
    }
}
