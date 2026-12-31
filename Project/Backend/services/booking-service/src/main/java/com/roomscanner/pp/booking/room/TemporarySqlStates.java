package com.roomscanner.pp.booking.room;

import java.sql.SQLException;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.UncategorizedSQLException;

/**
 * SQL states that mean the database is temporarily unable to accept the write, so the same event is worth trying
 * again. Spring leaves some of them uncategorized (for example 25006, a read-only shard during failover).
 * Any other state (a bad statement, a missing column, a refused value) is deterministic and is not retried.
 */
public final class TemporarySqlStates {

    private TemporarySqlStates() {}

    /** What a listener throws, so {@link RoomEventErrorHandling} tries again only if the database may recover. */
    public static DataAccessException retryable(UncategorizedSQLException failure) {
        return isTemporary(failure.getSQLException())
                ? new TransientDataAccessResourceException("The database is temporarily unavailable", failure) : failure;
    }

    static boolean isTemporary(SQLException failure) {
        String state = failure == null ? null : failure.getSQLState();
        if (state == null || state.length() < 2) {
            return false;
        }
        return switch (state.substring(0, 2)) {
            case "08", "53", "57" -> true; // connection lost, out of resources (disk full), shutdown or cancel
            default -> state.equals("25006") || state.equals("40001") || state.equals("40P01") || state.equals("55P03");
        };
    }
}
