package com.roomscanner.pp.booking.shard;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** /actuator/health is UP only when the directory and every shard answer. */
@Component
class BookingDatabasesHealthIndicator implements HealthIndicator {

    private static final String UP = "UP";
    private static final String DOWN = "DOWN";
    // The wait for a pooled connection is bounded by booking.databases.pool.connection-timeout; the check itself by this.
    private static final int CHECK_SECONDS = 2;

    private final BookingDatabases databases;

    BookingDatabasesHealthIndicator(BookingDatabases databases) {
        this.databases = databases;
    }

    @Override
    public Health health() {
        Map<String, String> statuses = new LinkedHashMap<>();
        statuses.put("directory", status(databases.directory()));
        for (ShardId shard : databases.shardIds()) {
            statuses.put("shard-" + shard.value(), status(databases.shard(shard)));
        }
        Health.Builder health = statuses.containsValue(DOWN) ? Health.down() : Health.up();
        return health.withDetails(statuses).build();
    }

    private static String status(JdbcTemplate database) {
        try {
            return database.execute((ConnectionCallback<Boolean>) connection -> connection.isValid(CHECK_SECONDS))
                    ? UP : DOWN;
        } catch (RuntimeException e) {
            return DOWN;
        }
    }
}
