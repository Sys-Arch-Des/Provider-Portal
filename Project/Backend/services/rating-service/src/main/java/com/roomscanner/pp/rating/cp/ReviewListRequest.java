package com.roomscanner.pp.rating.cp;

/**
 * Payload of {@code review.list.request} (CP-03): {@code platformId}, {@code providerId} and the contract's
 * {@code PageInput} fields, flat as in the contract's {@code X & PageInput}.
 *
 * @param platformId CP's platform code (contract §2), so CP finds the provider's reviews
 * @param providerId the PP provider whose reviews are asked for
 * @param cursor     CP's opaque cursor from the previous page, or {@code null} for the first page
 * @param limit      page size, 1 to 50 (contract §1: default 10, maximum 50)
 */
public record ReviewListRequest(String platformId, String providerId, String cursor, int limit) {
}
