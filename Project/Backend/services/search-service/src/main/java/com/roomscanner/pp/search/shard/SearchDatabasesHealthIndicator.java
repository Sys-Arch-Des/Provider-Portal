package com.roomscanner.pp.search.shard;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.stereotype.Component;

/**
 * /actuator/health is UP while at least one country can be searched, because the service still does useful work then.
 * The details name every database that is down.
 */
@Component
class SearchDatabasesHealthIndicator implements HealthIndicator {

    private static final String UP = "UP";
    private static final String DOWN = "DOWN";
    private static final int CHECK_SECONDS = 2;

    private final SearchDatabases databases;

    SearchDatabasesHealthIndicator(SearchDatabases databases) {
        this.databases = databases;
    }

    @Override
    public Health health() {
        Map<String, String> statuses = new LinkedHashMap<>();
        for (SearchDatabase database : databases.all()) {
            statuses.put(database.name(), status(database));
        }
        boolean anyCountryUp = databases.countries().stream().anyMatch(country -> UP.equals(statuses.get(country)));
        Health.Builder health = anyCountryUp ? Health.up() : Health.down();
        return health.withDetails(statuses).build();
    }

    private static String status(SearchDatabase database) {
        try {
            return database.jdbc().execute(
                    (ConnectionCallback<Boolean>) connection -> connection.isValid(CHECK_SECONDS)) ? UP : DOWN;
        } catch (RuntimeException e) {
            return DOWN;
        }
    }
}
