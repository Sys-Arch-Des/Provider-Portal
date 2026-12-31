package com.roomscanner.pp.search.shard;

import java.sql.SQLException;

/**
 * SQL states that mean the database is temporarily unable to accept the write, so the same event is worth trying
 * again. Spring leaves some of them uncategorized (for example 25006, a read-only database during failover).
 * Any other state (a bad statement, a missing column, a refused value) is deterministic and is not retried.
 * Used for room, rating (M2-64) and profile events (M2-67).
 */
public final class TemporarySqlStates {

    private TemporarySqlStates() {}

    public static boolean isTemporary(SQLException failure) {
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
