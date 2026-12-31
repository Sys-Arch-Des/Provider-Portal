package com.roomscanner.pp.account;

import java.util.UUID;

/**
 * Payload of a {@code provider.profile.updated} event on pp.profile.events (M2-67): what customers see of a provider.
 * Never add an email, a phone number or an address (PP-SEARCH-S02).
 *
 * @param category null until the provider chooses one on the Profile page
 * @param logoUrl  a full address, because the Customer Portal loads it from another site; null without a logo
 * @param version  rises by one with every event of this provider
 */
record ProviderProfileUpdated(UUID providerId, String name, String category, String logoUrl, long version) {
    static final String TYPE = "provider.profile.updated";
}
