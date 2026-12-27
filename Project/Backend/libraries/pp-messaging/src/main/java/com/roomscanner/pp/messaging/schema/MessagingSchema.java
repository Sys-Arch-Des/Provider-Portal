package com.roomscanner.pp.messaging.schema;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/**
 * Creates the outbox and inbox tables in one database. A service calls it once per database that holds data it
 * publishes events for: the single database of a simple service, or every shard of a sharded one.
 *
 * <p>The library keeps its own Flyway history table, so it never clashes with the service's own migrations, and
 * baselines at version 0 so a database that already has tables is accepted. It is safe to run on every start.
 */
public final class MessagingSchema {

    public static final String LOCATION = "classpath:db/pp-messaging";
    public static final String HISTORY_TABLE = "flyway_schema_history_pp_messaging";

    private MessagingSchema() {
    }

    public static void migrate(DataSource database) {
        Flyway.configure()
                .dataSource(database)
                .locations(LOCATION)
                .table(HISTORY_TABLE)
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .load()
                .migrate();
    }
}
