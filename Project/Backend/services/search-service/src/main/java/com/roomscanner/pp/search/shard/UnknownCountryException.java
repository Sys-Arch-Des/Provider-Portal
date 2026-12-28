package com.roomscanner.pp.search.shard;

/** No search database is configured for this country (maps to VALIDATION_ERROR). */
public class UnknownCountryException extends RuntimeException {

    public UnknownCountryException(String country) {
        super("Search does not cover country " + country);
    }
}
