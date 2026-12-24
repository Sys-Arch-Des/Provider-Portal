package com.roomscanner.pp.rating.cp;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The {@code data} of CP's {@code review.list.response} (CP-03): one page of a provider's active reviews.
 *
 * <p>Only the fields the contract lists are read: anything else CP might add (an email, an account ID) is dropped
 * when the reply is decoded, so it can never reach the provider. {@code customerName} is the display name CP approved.
 * {@code nextCursor} is CP's opaque cursor, {@code null} on the last page; PP passes it on and never builds one.
 */
public record ReviewPage(List<Review> items, String nextCursor) {

    public ReviewPage {
        items = items == null ? null : List.copyOf(items);
    }

    /** One active review as CP shows it. {@code comment} can be null when the guest left only stars. */
    public record Review(String reviewId, String customerName, Integer overall, String comment, Instant createdAt) {
    }

    /** Why this reply cannot be used, or empty if it can. CP's content is not changed or filtered. */
    public Optional<String> problem() {
        if (items == null) {
            return Optional.of("reply has no items");
        }
        for (Review review : items) {
            // List.copyOf in the constructor already refuses a null item.
            if (review.reviewId() == null) {
                return Optional.of("reply has a review without a reviewId");
            }
        }
        return Optional.empty();
    }
}
