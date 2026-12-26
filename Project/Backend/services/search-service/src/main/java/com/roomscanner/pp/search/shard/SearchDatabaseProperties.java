package com.roomscanner.pp.search.shard;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/** The Search Directory DB and one database per country, keyed by country code. */
@ConfigurationProperties("search.databases")
public record SearchDatabaseProperties(Connection directory, Map<String, Connection> countries, Pool pool) {

    public SearchDatabaseProperties(Connection directory, Map<String, Connection> countries) {
        this(directory, countries, null);
    }

    @ConstructorBinding
    public SearchDatabaseProperties {
        requireUrl("directory", directory);
        if (countries == null || countries.isEmpty()) {
            throw new IllegalArgumentException("search.databases.countries needs at least one country");
        }
        Map<String, Connection> byCode = new TreeMap<>();
        countries.forEach((key, connection) -> {
            String code = key.toUpperCase(Locale.ROOT); // a country added by environment variable arrives in lower case
            if (!code.matches("[A-Z]{2}")) {
                throw new IllegalArgumentException("search.databases.countries has an invalid country: " + key);
            }
            requireUrl("countries." + code, connection);
            if (byCode.put(code, connection) != null) {
                throw new IllegalArgumentException("search.databases.countries has country " + code + " twice");
            }
        });
        countries = byCode;
        pool = pool == null ? Pool.DEFAULT : pool;
    }

    private static void requireUrl(String name, Connection connection) {
        if (connection == null || connection.url() == null || connection.url().isBlank()) {
            throw new IllegalArgumentException("search.databases." + name + ".url is required");
        }
    }

    /** Settings of every connection pool. Both waits are short, so a stuck database is reported quickly. */
    public record Pool(int maxSize, Duration connectionTimeout, Duration socketTimeout) {

        static final Pool DEFAULT = new Pool(5, Duration.ofSeconds(1), Duration.ofSeconds(2));

        public Pool {
            if (maxSize < 1) {
                throw new IllegalArgumentException("search.databases.pool.max-size must be at least 1");
            }
            Objects.requireNonNull(connectionTimeout, "search.databases.pool.connection-timeout");
            if (connectionTimeout.compareTo(Duration.ofMillis(250)) < 0) {
                throw new IllegalArgumentException("search.databases.pool.connection-timeout must be at least 250 ms");
            }
            Objects.requireNonNull(socketTimeout, "search.databases.pool.socket-timeout");
            if (socketTimeout.toSeconds() < 1) { // the driver counts whole seconds, and 0 means no limit
                throw new IllegalArgumentException("search.databases.pool.socket-timeout must be at least 1 s");
            }
        }
    }

    public record Connection(String url, String username, String password) {

        @Override
        public String toString() {
            return "Connection[url=" + url + ", username=" + username + ", password=***]";
        }
    }
}
