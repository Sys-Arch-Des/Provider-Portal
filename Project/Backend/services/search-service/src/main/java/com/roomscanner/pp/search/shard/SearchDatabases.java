package com.roomscanner.pp.search.shard;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The Search Directory DB and the search DB of every country (PP-SEARCH-U01), each migrated with its own schema
 * (classpath:db/directory and classpath:db/country). They start and fail on their own: one that is down leaves the
 * others working.
 */
@Component
public class SearchDatabases implements AutoCloseable {

    private final SearchDatabase directory;
    private final Map<String, SearchDatabase> countries = new TreeMap<>();

    public SearchDatabases(SearchDatabaseProperties properties) {
        directory = new SearchDatabase("directory", properties.directory(), properties.pool(),
                "classpath:db/directory", Map.of());
        properties.countries().forEach((country, connection) -> countries.put(country,
                new SearchDatabase(country, connection, properties.pool(), "classpath:db/country",
                        Map.of("country", country))));
        startMissing();
    }

    /** Opens every database that is not ready yet, all at once: one that hangs must not make the others wait. */
    @Scheduled(initialDelayString = "${search.databases.retry-interval:10s}",
            fixedDelayString = "${search.databases.retry-interval:10s}")
    public void startMissing() {
        try (ExecutorService threads = Executors.newCachedThreadPool()) { // close() waits until all have finished
            all().forEach(database -> threads.execute(database::startIfNeeded));
        }
    }

    public JdbcTemplate directory() {
        return directory.jdbc();
    }

    /** The country must be one of {@link #countries()}. */
    JdbcTemplate country(String country) {
        return countries.get(country).jdbc();
    }

    public Set<String> countries() {
        return Set.copyOf(countries.keySet());
    }

    List<SearchDatabase> all() {
        List<SearchDatabase> all = new ArrayList<>(countries.values());
        all.add(directory);
        return all;
    }

    @Override
    public void close() {
        all().forEach(SearchDatabase::close);
    }
}
