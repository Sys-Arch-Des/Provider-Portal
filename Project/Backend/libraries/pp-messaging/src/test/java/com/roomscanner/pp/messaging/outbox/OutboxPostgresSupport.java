package com.roomscanner.pp.messaging.outbox;

import com.roomscanner.pp.messaging.schema.MessagingSchema;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/** One database of a shared Postgres 17 container: the outbox and inbox tests make one per "shard". */
final class OutboxPostgresSupport {

    private OutboxPostgresSupport() {
    }

    static PostgreSQLContainer<?> container() {
        return new PostgreSQLContainer<>("postgres:17-alpine");
    }

    /** A fresh empty database, so tests never see each other's rows. */
    static Database newDatabase(PostgreSQLContainer<?> postgres) {
        String name = "shard_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection admin = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()).getConnection(); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        String url = postgres.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
        return new Database(new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword()));
    }

    static Database migratedDatabase(PostgreSQLContainer<?> postgres) {
        Database database = newDatabase(postgres);
        MessagingSchema.migrate(database.dataSource());
        return database;
    }

    record Database(DataSource dataSource, JdbcTemplate jdbc, TransactionTemplate transaction) {

        Database(DataSource dataSource) {
            this(dataSource, new JdbcTemplate(dataSource),
                    new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        }

        long count(String table) {
            Long count = jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
            return count == null ? 0 : count;
        }
    }
}
