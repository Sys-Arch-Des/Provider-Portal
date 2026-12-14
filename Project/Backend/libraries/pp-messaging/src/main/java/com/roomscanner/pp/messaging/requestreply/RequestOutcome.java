package com.roomscanner.pp.messaging.requestreply;

import com.roomscanner.pp.messaging.Reply.MessageError;

/**
 * Result of one logical request (retry decision D1). Callers switch over the three cases; {@code Unknown}
 * means reconcile, never reject. Same shape as CP's {@code RequestOutcome}.
 *
 * @param <T> type of the reply's {@code data} object
 */
public sealed interface RequestOutcome<T> {

    /** The logical request's correlationId, the same on every attempt. */
    String correlationId();

    /** How many attempts were published (1 to 1 + maxResends). */
    int attemptsSent();

    /** A reply carried {@code {"data": ...}}. {@code repliedAttempt} is the attempt the reply echoed. */
    record Success<T>(String correlationId, int attemptsSent, int repliedAttempt, T data)
            implements RequestOutcome<T> {
    }

    /** A reply carried {@code {"error": ...}}: a definitive answer from the other portal. */
    record ErrorReply<T>(String correlationId, int attemptsSent, int repliedAttempt, MessageError error)
            implements RequestOutcome<T> {
    }

    /**
     * No reply to any attempt. The write may or may not have happened, so keep the order or payment open and
     * reconcile it.
     */
    record Unknown<T>(String correlationId, int attemptsSent) implements RequestOutcome<T> {
    }
}
