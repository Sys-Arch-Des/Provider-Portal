package com.roomscanner.pp.search.query;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * Where a page of providers ended: the four values the providers are ordered by. The next page starts right after them,
 * so a provider that appears or leaves in between does not shift the others.
 *
 * @param rating -1 for a provider without a rating, which comes last
 */
record PagePosition(float relevance, float similarity, BigDecimal rating, UUID providerId) {

    private static final String RATING = "-1|[0-5](\\.\\d{1,2})?";

    /** The opaque cursor of the contract. It is valid only for the search it was made for. */
    String toCursor(SearchCriteria criteria) {
        String text = String.join(" ", criteria.fingerprint(), String.valueOf(relevance), String.valueOf(similarity),
                rating.toPlainString(), providerId.toString());
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** @throws IllegalArgumentException if this is not a cursor of this search (maps to VALIDATION_ERROR) */
    static PagePosition fromCursor(String cursor, SearchCriteria criteria) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(" ");
            if (parts.length == 5 && parts[0].equals(criteria.fingerprint()) && parts[3].matches(RATING)) {
                return new PagePosition(Float.parseFloat(parts[1]), Float.parseFloat(parts[2]),
                        new BigDecimal(parts[3]), UUID.fromString(parts[4]));
            }
        } catch (IllegalArgumentException notACursor) {
            // the same answer as below
        }
        throw new IllegalArgumentException("The cursor does not belong to this search");
    }
}
