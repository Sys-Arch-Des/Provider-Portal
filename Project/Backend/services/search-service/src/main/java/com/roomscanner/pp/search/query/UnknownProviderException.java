package com.roomscanner.pp.search.query;

import java.util.UUID;

/** The provider has no room in this city (maps to PROVIDER_NOT_FOUND). */
public class UnknownProviderException extends RuntimeException {

    public UnknownProviderException(UUID providerId, String city) {
        super("Provider " + providerId + " has no room in " + city);
    }
}
