package com.roomscanner.pp.rating.cp;

import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.ReplyError;

/**
 * What came of one CP-02 request. Callers switch over the three cases. {@link Unavailable} is a technical failure
 * and must never be shown as "no ratings" (contract §8, rule 3: no silent conversion).
 */
public sealed interface RatingStatsResult {

    /** The request's correlationId, the same on every resend (D1). */
    String correlationId();

    /** CP answered with the provider's statistics. */
    record Found(String correlationId, RatingStatistics statistics) implements RatingStatsResult {
    }

    /** CP answered with a final error ({@code retryable: false}), a definitive answer. */
    record Refused(String correlationId, ReplyError error) implements RatingStatsResult {
    }

    /**
     * No usable answer: CP did not reply to any attempt, answered with a retryable error, or replied with something
     * that does not fit the request.
     * Reported to the provider as the contract's {@code TEMPORARILY_UNAVAILABLE}.
     */
    record Unavailable(String correlationId, String reason) implements RatingStatsResult {

        public ErrorCode code() {
            return ErrorCode.TEMPORARILY_UNAVAILABLE;
        }
    }
}
