package com.roomscanner.pp.messaging;

import java.time.Duration;
import java.util.Objects;

/**
 * Decision D1: the first send plus up to three resends, five seconds to wait for each reply.
 * When every attempt times out the outcome is unknown and must be reconciled, never treated as a rejection.
 *
 * @param maxResends   resends after the first send
 * @param replyTimeout how long to wait for the reply to one attempt
 */
public record RetryPolicy(int maxResends, Duration replyTimeout) {

    public static final RetryPolicy DEFAULT = new RetryPolicy(3, Duration.ofSeconds(5));

    public RetryPolicy {
        if (maxResends < 0) {
            throw new IllegalArgumentException("maxResends must be zero or more");
        }
        Objects.requireNonNull(replyTimeout, "replyTimeout");
        if (replyTimeout.isZero() || replyTimeout.isNegative()) {
            throw new IllegalArgumentException("replyTimeout must be positive");
        }
    }

    /** Whether another resend is allowed after the given attempt (attempts start at 1). */
    public boolean canResend(int attempt) {
        return attempt <= maxResends;
    }

    public int maxAttempts() {
        return maxResends + 1;
    }
}
