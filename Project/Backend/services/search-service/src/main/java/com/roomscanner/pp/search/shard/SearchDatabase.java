package com.roomscanner.pp.search.shard;

import java.util.Map;
import java.util.Properties;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * One database of the Search Service. It is ready once its tables are migrated and its pool is open. A database that
 * is down at start does not stop the service: {@link SearchDatabases} tries it again until it is ready.
 */
class SearchDatabase implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SearchDatabase.class);
    private static final String CONNECT_SECONDS = "5";
    private static final String MIGRATION_ANSWER_SECONDS = "60"; // per statement; a hanging database must not block the others

    private final String name;
    private final SearchDatabaseProperties.Connection connection;
    private final SearchDatabaseProperties.Pool pool;
    private final String migrations;
    private final Map<String, String> placeholders;

    private volatile JdbcTemplate jdbc; // null until ready
    private HikariDataSource dataSource;
    private boolean closed;

    SearchDatabase(String name, SearchDatabaseProperties.Connection connection, SearchDatabaseProperties.Pool pool,
            String migrations, Map<String, String> placeholders) {
        this.name = name;
        this.connection = connection;
        this.pool = pool;
        this.migrations = migrations;
        this.placeholders = placeholders;
    }

    String name() {
        return name;
    }

    /** Never waits for a database that is not ready: the caller gets the error at once. */
    JdbcTemplate jdbc() {
        JdbcTemplate ready = jdbc;
        if (ready == null) {
            throw new SearchDatabaseUnavailableException(name);
        }
        return ready;
    }

    synchronized void startIfNeeded() {
        if (jdbc != null || closed) {
            return;
        }
        try {
            migrate();
            dataSource = openPool();
            jdbc = new JdbcTemplate(dataSource);
            log.info("Search database {} is ready", name);
        } catch (RuntimeException e) {
            // The message is enough, and this repeats every few seconds while the database is down.
            log.error("Search database {} is not available, will try again: {}", name, e.getMessage());
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (dataSource != null) {
            dataSource.close();
        }
    }

    private void migrate() {
        // Not from the pool: a migration may run longer than the pool's socket timeout.
        DriverManagerDataSource direct = new DriverManagerDataSource(connection.url(), connection.username(),
                connection.password());
        Properties limits = new Properties();
        limits.setProperty("loginTimeout", CONNECT_SECONDS);
        limits.setProperty("socketTimeout", MIGRATION_ANSWER_SECONDS);
        direct.setConnectionProperties(limits);
        // Baselining at 0 lets pp-messaging add its own tables to these databases, whichever runs first.
        Flyway.configure().dataSource(direct).locations(migrations).placeholders(placeholders)
                .baselineOnMigrate(true).baselineVersion("0")
                .load().migrate();
    }

    private HikariDataSource openPool() {
        HikariConfig config = new HikariConfig();
        config.setPoolName("search-" + name);
        config.setMaximumPoolSize(pool.maxSize());
        config.setConnectionTimeout(pool.connectionTimeout().toMillis());
        // The test of a pooled connection before it is used. Its default of 5 s would replace the socket timeout.
        config.setValidationTimeout(pool.connectionTimeout().toMillis());
        // PostgreSQL driver, whole seconds. It must be text: the driver ignores a number here, without an error.
        config.addDataSourceProperty("socketTimeout", String.valueOf(pool.socketTimeout().toSeconds()));
        config.setJdbcUrl(connection.url());
        config.setUsername(connection.username());
        config.setPassword(connection.password());
        return new HikariDataSource(config);
    }
}
