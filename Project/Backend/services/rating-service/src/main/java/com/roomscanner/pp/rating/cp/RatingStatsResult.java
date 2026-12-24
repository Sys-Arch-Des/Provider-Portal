package com.roomscanner.pp.rating.cp;

import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.ReplyError;

/**
 * What came of one CP-02 request. Callers switch over the three cases. {@link Unavailable} is a technical failure
 * and must never be shown as "no ratings" (contract §8, rule 3: no silent conversion).
 */
public sealed interface RatingStatsResult {

    /** The request's correlationId, the same on every resend (D1); {@code null} when the answer came from the cache. */
    String correlationId();

    /** How many attempts were published (1 to 4 under D1); 0 when the answer came from the cache (M2-38c). */
    int attempts();

    /** CP answered with the provider's statistics. */
    record Found(String correlationId, RatingStatistics statistics, int attempts) implements RatingStatsResult {

        public Found(String correlationId, RatingStatistics statistics) {
            this(correlationId, statistics, 1);
        }
    }

    /** CP answered with a final error ({@code retryable: false}), a definitive answer. */
    record Refused(String correlationId, ReplyError error, int attempts) implements RatingStatsResult {

        public Refused(String correlationId, ReplyError error) {
            this(correlationId, error, 1);
        }
    }

    /**
     * No usable answer: CP did not reply to any attempt, answered with a retryable error, or replied with something
     * that does not fit the request.
     * Reported to the provider as the contract's {@code TEMPORARILY_UNAVAILABLE}.
     */
    record Unavailable(String correlationId, String reason, int attempts) implements RatingStatsResult {

        public Unavailable(String correlationId, String reason) {
            this(correlationId, reason, 1);
        }

        public ErrorCode code() {
            return ErrorCode.TEMPORARILY_UNAVAILABLE;
        }
    }
}
