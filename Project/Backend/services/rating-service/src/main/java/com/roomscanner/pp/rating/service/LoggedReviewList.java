package com.roomscanner.pp.rating.service;

import com.roomscanner.pp.rating.cp.ReviewListClient;
import com.roomscanner.pp.rating.cp.ReviewListResult;
import com.roomscanner.pp.rating.cp.ReviewListSource;
import com.roomscanner.pp.rating.domain.RatingScope;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * CP-03 review pages with each request logged in {@code rating_request} (M2-38c). Pages are not cached: CP pages
 * them and an archived review must disappear at once. The log is written on the rating workers; the page is returned
 * as soon as CP answers.
 */
@Component
@Primary
class LoggedReviewList implements ReviewListSource {

    private final ReviewListClient cp;
    private final RatingRequestLog requests;

    LoggedReviewList(ReviewListClient cp, RatingRequestLog requests) {
        this.cp = cp;
        this.requests = requests;
    }

    @Override
    public CompletableFuture<ReviewListResult> fetch(UUID providerId, String cursor, int limit) {
        if (limit < 1 || limit > ReviewListClient.MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be 1 to " + ReviewListClient.MAX_LIMIT + ", was " + limit);
        }
        RatingRequestLog.Entry entry = requests.start(providerId, RatingScope.REVIEWS);
        return cp.fetch(providerId, cursor, limit, entry.correlationId()).thenApply(result -> {
            switch (result) {
                case ReviewListResult.Found found -> requests.succeeded(entry, found.attempts());
                case ReviewListResult.Refused refused ->
                        requests.failed(entry, refused.attempts(), true, refused.error().code());
                case ReviewListResult.Unavailable unavailable ->
                        requests.failed(entry, unavailable.attempts(), false, unavailable.reason());
            }
            return result;
        });
    }
}
