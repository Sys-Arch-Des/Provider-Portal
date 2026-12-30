package com.roomscanner.pp.search.room;

import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Applies one event about a provider to every country's search database: a search reads only one database
 * (PP-SEARCH-U01), and a provider can have rooms in any country, so each one keeps its own copy. Used for ratings
 * (M2-64) and profiles (M2-67).
 */
public final class EveryCountry {

    private final SearchDatabases databases;
    private final SearchShardRouter router;

    public EveryCountry(SearchDatabases databases, SearchShardRouter router) {
        this.databases = databases;
        this.router = router;
    }

    /**
     * Writes every country, also after one fails, so a country that is down does not hold back this event for the
     * others; then throws, so the error handler tries the event again (the events behind it wait). A temporary failure
     * is thrown before a lasting one, so an event that one country refuses and another cannot reach yet is retried,
     * not set aside. A country already written is written again, so {@code write} must be safe to repeat.
     */
    public void write(Consumer<JdbcTemplate> write) {
        RuntimeException failure = null;
        for (String country : new TreeSet<>(databases.countries())) {
            try {
                write.accept(router.forCountry(country));
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else if (temporary(e) && !temporary(failure)) {
                    e.addSuppressed(failure);
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** The failures the shared error handler tries again (RoomEventErrorHandling), and temporary SQL states. */
    private static boolean temporary(RuntimeException failure) {
        if (failure instanceof SearchDatabaseUnavailableException || failure instanceof TransientDataAccessException
                || failure instanceof RecoverableDataAccessException
                || failure instanceof DataAccessResourceFailureException) {
            return true;
        }
        return failure instanceof UncategorizedSQLException sql && TemporarySqlStates.isTemporary(sql.getSQLException());
    }
}
