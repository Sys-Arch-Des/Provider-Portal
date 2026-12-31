package com.roomscanner.pp.search.profile;

import java.util.Objects;
import java.util.UUID;

/**
 * Payload of a {@code provider.profile.updated} event on pp.profile.events (published by the Account Service, M2-67).
 *
 * @param category null until the provider has chosen one; such a provider is not in PP-01 and PP-02 yet
 * @param logoUrl  null without a logo
 * @param version  rises with every event of this provider
 */
record ProviderProfileUpdated(UUID providerId, String name, String category, String logoUrl, Long version) {

    static final String TYPE = "provider.profile.updated";

    ProviderProfileUpdated {
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(version, "version");
    }
}
