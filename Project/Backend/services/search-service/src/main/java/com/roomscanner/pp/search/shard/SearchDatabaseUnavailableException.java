package com.roomscanner.pp.search.shard;

/** This database is down or not configured on this instance (maps to TEMPORARILY_UNAVAILABLE, retryable). */
public class SearchDatabaseUnavailableException extends RuntimeException {

    public SearchDatabaseUnavailableException(String database) {
        super("Search database " + database + " is not available");
    }
}
