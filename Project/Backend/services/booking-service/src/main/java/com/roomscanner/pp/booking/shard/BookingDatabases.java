package com.roomscanner.pp.booking.shard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import com.roomscanner.pp.messaging.schema.MessagingSchema;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The Booking Directory DB and every Booking shard DB, each migrated with its own schema
 * (classpath:db/directory and classpath:db/shard).
 */
public class BookingDatabases implements AutoCloseable {

    private final JdbcTemplate directory;
    private final Map<ShardId, JdbcTemplate> shards = new LinkedHashMap<>();
    private final List<HikariDataSource> pools = new ArrayList<>();

    public BookingDatabases(BookingDatabaseProperties properties) {
        try {
            this.directory = migrated(properties.directory(), properties.pool(), "classpath:db/directory",
                    "booking-directory", false);
            for (BookingDatabaseProperties.ShardConnection shard : properties.shards()) {
                ShardId id = ShardId.of(shard.id());
                JdbcTemplate database = migrated(shard.connection(), properties.pool(), "classpath:db/shard",
                        "booking-shard-" + shard.id(), true);
                shards.put(id, database);
            }
        } catch (RuntimeException e) {
            close(); // do not leave the pools of the databases that did start
            throw e;
        }
    }

    public JdbcTemplate directory() {
        return directory;
    }

    public JdbcTemplate shard(ShardId id) {
        JdbcTemplate shard = shards.get(id);
        if (shard == null) {
            throw new IllegalStateException("No booking shard configured with id " + id.value());
        }
        return shard;
    }

    public Set<ShardId> shardIds() {
        return Collections.unmodifiableSet(shards.keySet());
    }

    @Override
    public void close() {
        pools.forEach(HikariDataSource::close);
    }

    private JdbcTemplate migrated(BookingDatabaseProperties.Connection connection, BookingDatabaseProperties.Pool pool,
            String location, String poolName, boolean withMessaging) {
        // Not from the pool: a migration may run longer than the pool's socket timeout.
        DataSource migrations = new DriverManagerDataSource(connection.url(), connection.username(), connection.password());
        // pp-messaging puts its own tables (and Flyway history table) in these databases. Baselining at 0 lets this
        // migration run whichever library touches a database first; V1 still applies.
        Flyway.configure().dataSource(migrations).locations(location)
                .baselineOnMigrate(true).baselineVersion("0")
                .load().migrate();
        if (withMessaging) {
            // Outbox and inbox of this shard: the event row must be in the same database as the change.
            MessagingSchema.migrate(migrations);
        }
        return new JdbcTemplate(dataSource(connection, pool, poolName));
    }

    private DataSource dataSource(BookingDatabaseProperties.Connection connection, BookingDatabaseProperties.Pool pool,
            String poolName) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(poolName);
        config.setMaximumPoolSize(pool.maxSize());
        config.setConnectionTimeout(pool.connectionTimeout().toMillis());
        // PostgreSQL driver, whole seconds. It must be text: the driver ignores a number here, without an error.
        config.addDataSourceProperty("socketTimeout", String.valueOf(pool.socketTimeout().toSeconds()));
        config.setJdbcUrl(connection.url());
        config.setUsername(connection.username());
        config.setPassword(connection.password());
        HikariDataSource dataSource = new HikariDataSource(config); // connects now, not at the first quote
        pools.add(dataSource);
        return dataSource;
    }
}
