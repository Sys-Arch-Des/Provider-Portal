package com.roomscanner.pp.account;

import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.roomscanner.pp.messaging.schema.MessagingSchema;

final class AccountDatabaseMigrator {

    private static final Logger LOG = LoggerFactory.getLogger(AccountDatabaseMigrator.class);
    private static final String DIRECTORY_MIGRATIONS = "classpath:db/migration/directory";
    private static final String SHARD_MIGRATIONS = "classpath:db/migration/shard";

    private final DataSource directory;
    private final DataSource shard1;
    private final DataSource shard2;

    AccountDatabaseMigrator(DataSource directory, DataSource shard1, DataSource shard2) {
        this.directory = directory;
        this.shard1 = shard1;
        this.shard2 = shard2;
    }

    void migrate() {
        migrate("directory", directory, DIRECTORY_MIGRATIONS);
        validateShardRegistry();
        migrateShard("shard-1", shard1);
        migrateShard("shard-2", shard2);
    }

    private static void migrateShard(String target, DataSource dataSource) {
        migrate(target, dataSource, SHARD_MIGRATIONS);
        LOG.info("Migrating shared messaging schema for Account Service database {}", target);
        try {
            MessagingSchema.migrate(dataSource);
        } catch (FlywayException e) {
            throw new IllegalStateException("Account Service messaging migration failed for " + target, e);
        }
    }

    private static void migrate(String target, DataSource dataSource, String location) {
        LOG.info("Migrating Account Service database {}", target);
        try {
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations(location)
                    .failOnMissingLocations(true)
                    .load()
                    .migrate();
        } catch (FlywayException e) {
            throw new IllegalStateException("Account Service migration failed for " + target, e);
        }
    }

    private void validateShardRegistry() {
        try (var connection = directory.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT destination_ref, is_default FROM shard")) {
            var destinations = new HashSet<String>();
            int defaults = 0;
            while (rows.next()) {
                destinations.add(rows.getString("destination_ref"));
                if (rows.getBoolean("is_default")) {
                    defaults++;
                }
            }
            if (!destinations.equals(Set.of("shard-1", "shard-2")) || defaults != 1) {
                throw new IllegalStateException(
                        "Account directory must reference the two configured shards and have one default");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not validate the Account Service directory shard registry", e);
        }
    }
}
