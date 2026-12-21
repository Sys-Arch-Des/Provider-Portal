package com.roomscanner.pp.rating.cp;

import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.ReplyError;

/**
 * What came of one CP-03 request, like {@link RatingStatsResult}. {@link Unavailable} is a technical failure and must
 * never be shown as "no reviews" (contract §8, rule 3).
 */
public sealed interface ReviewListResult {

    /** The request's correlationId, the same on every resend (D1). */
    String correlationId();

    /** CP answered with a page of reviews (possibly empty). */
    record Found(String correlationId, ReviewPage page) implements ReviewListResult {
    }

    /** CP answered with a final error ({@code retryable: false}), for example a cursor it no longer accepts. */
    record Refused(String correlationId, ReplyError error) implements ReviewListResult {
    }

    /** No usable answer: no reply after the resends, a retryable error, or a reply that does not fit. */
    record Unavailable(String correlationId, String reason) implements ReviewListResult {

        public ErrorCode code() {
            return ErrorCode.TEMPORARILY_UNAVAILABLE;
        }
    }
}
