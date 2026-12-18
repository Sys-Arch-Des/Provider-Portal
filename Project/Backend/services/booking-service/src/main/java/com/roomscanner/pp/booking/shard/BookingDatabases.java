package com.roomscanner.pp.booking.shard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import com.roomscanner.pp.messaging.schema.MessagingSchema;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;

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
                    "booking-directory");
            for (BookingDatabaseProperties.ShardConnection shard : properties.shards()) {
                ShardId id = ShardId.of(shard.id());
                JdbcTemplate database = migrated(shard.connection(), properties.pool(), "classpath:db/shard",
                        "booking-shard-" + shard.id());
                // Outbox and inbox of this shard: the event row must be in the same database as the change.
                MessagingSchema.migrate(database.getDataSource());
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
            String location, String poolName) {
        DataSource dataSource = dataSource(connection, pool, poolName);
        // pp-messaging puts its own tables (and Flyway history table) in these databases. Baselining at 0 lets this
        // migration run whichever library touches a database first; V1 still applies.
        Flyway.configure().dataSource(dataSource).locations(location)
                .baselineOnMigrate(true).baselineVersion("0")
                .load().migrate();
        return new JdbcTemplate(dataSource);
    }

    private DataSource dataSource(BookingDatabaseProperties.Connection connection, BookingDatabaseProperties.Pool pool,
            String poolName) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setPoolName(poolName);
        dataSource.setMaximumPoolSize(pool.maxSize());
        dataSource.setConnectionTimeout(pool.connectionTimeout().toMillis());
        dataSource.setJdbcUrl(connection.url());
        dataSource.setUsername(connection.username());
        dataSource.setPassword(connection.password());
        pools.add(dataSource);
        return dataSource;
    }
}
