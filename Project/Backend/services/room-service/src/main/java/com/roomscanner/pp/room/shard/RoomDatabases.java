package com.roomscanner.pp.room.shard;

import com.roomscanner.pp.messaging.schema.MessagingSchema;
import com.zaxxer.hikari.HikariDataSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Opens the Room Directory DB and every Room shard, and migrates each one
 * (classpath:db/directory and classpath:db/shard) before anything uses it. The outbox and inbox tables of
 * {@code pp-messaging} are created in every shard too. Migrations use a connection of their own, because one may take
 * longer than a request is allowed to.
 */
public class RoomDatabases implements AutoCloseable {

    /**
     * How long a request waits for a connection before it fails with a 503. Hikari's default is 30 s, which keeps a
     * caller waiting that long when PostgreSQL is down; the Retry-After of the 503 is 5 s.
     */
    private static final long CONNECTION_TIMEOUT_MS = 3_000;

    /** The check of a pooled connection before it is used. Hikari's default of 5 s is longer than the wait above. */
    private static final long VALIDATION_TIMEOUT_MS = 1_000;

    /**
     * Seconds to wait for the database's answer, a row lock included. Without it a request to a database that hangs
     * never ends. These are texts because the PostgreSQL driver ignores a number here, without an error.
     */
    private static final String ANSWER_TIMEOUT_SECONDS = "3";

    // For migrations, the same limits as in Search and Account.
    private static final String MIGRATION_LOGIN_TIMEOUT_SECONDS = "5";
    private static final String MIGRATION_ANSWER_TIMEOUT_SECONDS = "60"; // for each statement

    private final DataSource directory;
    private final Map<String, DataSource> shards = new LinkedHashMap<>();
    private final List<HikariDataSource> pools = new ArrayList<>();

    public RoomDatabases(RoomDatabaseProperties properties) {
        try {
            this.directory = migrated(properties.directory(), "room-directory", "classpath:db/directory", Map.of());
            for (RoomDatabaseProperties.Shard shard : properties.shards()) {
                DataSource dataSource = migrated(shard.connection(), "room-shard-" + shard.country(),
                        "classpath:db/shard", Map.of("shard_country", shard.country()));
                // The library runs this again through the pool, and then has nothing left to do.
                MessagingSchema.migrate(forMigration(shard.connection()));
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
        Flyway.configure().dataSource(forMigration(connection)).locations(location).placeholders(placeholders)
                .load().migrate();
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setPoolName(name);
        dataSource.setJdbcUrl(connection.url());
        dataSource.setUsername(connection.username());
        dataSource.setPassword(connection.password());
        dataSource.setConnectionTimeout(CONNECTION_TIMEOUT_MS);
        dataSource.setValidationTimeout(VALIDATION_TIMEOUT_MS);
        dataSource.addDataSourceProperty("socketTimeout", ANSWER_TIMEOUT_SECONDS);
        pools.add(dataSource);
        return dataSource;
    }

    /** Not from the pool: a migration may take longer than a request is allowed to. */
    private static DataSource forMigration(RoomDatabaseProperties.Connection connection) {
        Properties limits = new Properties();
        limits.setProperty("loginTimeout", MIGRATION_LOGIN_TIMEOUT_SECONDS);
        limits.setProperty("socketTimeout", MIGRATION_ANSWER_TIMEOUT_SECONDS);
        var dataSource = new DriverManagerDataSource(connection.url(), connection.username(), connection.password());
        dataSource.setConnectionProperties(limits);
        return dataSource;
    }
}
