package com.roomscanner.pp.room.shard;

import com.zaxxer.hikari.HikariDataSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import com.roomscanner.pp.messaging.schema.MessagingSchema;
import org.flywaydb.core.Flyway;

/**
 * Opens the Room Directory DB and every Room shard, and migrates each one
 * (classpath:db/directory and classpath:db/shard) before anything uses it. Every shard also gets the outbox and
 * inbox tables of {@code pp-messaging}, because an event must be saved in the shard of its change.
 */
public class RoomDatabases implements AutoCloseable {

    /**
     * How long a request waits for a connection before it fails with a 503. Hikari's default is 30 s, which keeps a
     * caller waiting that long when PostgreSQL is down; the Retry-After of the 503 is 5 s.
     */
    private static final long CONNECTION_TIMEOUT_MS = 3_000;

    private final DataSource directory;
    private final Map<String, DataSource> shards = new LinkedHashMap<>();
    private final List<HikariDataSource> pools = new ArrayList<>();

    public RoomDatabases(RoomDatabaseProperties properties) {
        try {
            this.directory = migrated(properties.directory(), "room-directory", "classpath:db/directory", Map.of());
            for (RoomDatabaseProperties.Shard shard : properties.shards()) {
                DataSource dataSource = migrated(shard.connection(), "room-shard-" + shard.country(),
                        "classpath:db/shard", Map.of("shard_country", shard.country()));
                MessagingSchema.migrate(dataSource);
                shards.put(shard.country(), dataSource);
            }
        } catch (RuntimeException e) {
            close(); // do not leave the pools of the databases that did start
            throw e;
        }
    }

    public DataSource directory() {
        return directory;
    }

    /** Country code to shard, in configuration order. */
    public Map<String, DataSource> shards() {
        return Collections.unmodifiableMap(shards);
    }

    @Override
    public void close() {
        pools.forEach(HikariDataSource::close);
    }

    private DataSource migrated(RoomDatabaseProperties.Connection connection, String name, String location,
                                Map<String, String> placeholders) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setPoolName(name);
        dataSource.setJdbcUrl(connection.url());
        dataSource.setUsername(connection.username());
        dataSource.setPassword(connection.password());
        dataSource.setConnectionTimeout(CONNECTION_TIMEOUT_MS);
        pools.add(dataSource);
        Flyway.configure().dataSource(dataSource).locations(location).placeholders(placeholders).load().migrate();
        return dataSource;
    }
}
