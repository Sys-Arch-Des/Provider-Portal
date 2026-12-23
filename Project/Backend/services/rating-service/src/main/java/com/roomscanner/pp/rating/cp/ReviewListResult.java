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

    /** How many attempts were published (1 to 4 under D1). */
    int attempts();

    /** CP answered with a page of reviews (possibly empty). */
    record Found(String correlationId, ReviewPage page, int attempts) implements ReviewListResult {

        public Found(String correlationId, ReviewPage page) {
            this(correlationId, page, 1);
        }
    }

    /** CP answered with a final error ({@code retryable: false}), for example a cursor it no longer accepts. */
    record Refused(String correlationId, ReplyError error, int attempts) implements ReviewListResult {

        public Refused(String correlationId, ReplyError error) {
            this(correlationId, error, 1);
        }
    }

    /** No usable answer: no reply after the resends, a retryable error, or a reply that does not fit. */
    record Unavailable(String correlationId, String reason, int attempts) implements ReviewListResult {

        public Unavailable(String correlationId, String reason) {
            this(correlationId, reason, 1);
        }

        public ErrorCode code() {
            return ErrorCode.TEMPORARILY_UNAVAILABLE;
        }
    }
}
