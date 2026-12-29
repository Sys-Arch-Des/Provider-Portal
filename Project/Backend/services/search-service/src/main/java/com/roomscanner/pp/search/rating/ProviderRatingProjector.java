package com.roomscanner.pp.search.rating;

import com.roomscanner.pp.search.room.TemporarySqlStates;
import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import java.sql.Timestamp;
import java.util.TreeSet;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Writes a provider's rating to search_provider_rating in every country's search database (M2-64). A search reads
 * only one database (PP-SEARCH-U01), and a provider can have rooms in any country, so each one keeps its own copy.
 *
 * <p>Only a newer rating replaces the stored one ({@code refreshed_at}), so the same event twice, or an older one
 * arriving late, changes nothing, and an event that failed halfway is safe to apply again. The average is kept with
 * one decimal, as Search shows it ({@code numeric(2,1)}: 4.25 is stored as 4.3).
 */
@Component
class ProviderRatingProjector {

    private final SearchDatabases databases;
    private final SearchShardRouter router;

    ProviderRatingProjector(SearchDatabases databases, SearchShardRouter router) {
        this.databases = databases;
        this.router = router;
    }

    /**
     * Writes every country, also after one fails, so a country that is down does not hold back this event for the
     * others; then throws, so the error handler tries the event again (the events behind it wait). A temporary failure
     * is thrown before a lasting one, so an event that one country refuses and another cannot reach yet is retried,
     * not set aside. A country already written is written again harmlessly ({@code refreshed_at}).
     */
    void apply(ProviderRatingUpdated rating) {
        RuntimeException failure = null;
        for (String country : new TreeSet<>(databases.countries())) {
            try {
                write(router.forCountry(country), rating);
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
    static boolean temporary(RuntimeException failure) {
        if (failure instanceof SearchDatabaseUnavailableException || failure instanceof TransientDataAccessException
                || failure instanceof RecoverableDataAccessException
                || failure instanceof DataAccessResourceFailureException) {
            return true;
        }
        return failure instanceof UncategorizedSQLException sql && TemporarySqlStates.isTemporary(sql.getSQLException());
    }

    private static void write(JdbcTemplate country, ProviderRatingUpdated rating) {
        country.update("""
                INSERT INTO search_provider_rating (provider_id, overall_rating, rating_count, refreshed_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (provider_id) DO UPDATE
                SET overall_rating = excluded.overall_rating, rating_count = excluded.rating_count,
                    refreshed_at = excluded.refreshed_at
                WHERE search_provider_rating.refreshed_at < excluded.refreshed_at
                """, rating.providerId(), rating.overallRating(), rating.ratingCount(),
                Timestamp.from(rating.refreshedAt()));
    }
}
