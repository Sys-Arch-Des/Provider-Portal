package com.roomscanner.pp.messaging.requestreply;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.Reply.MessageError;

/**
 * Result of one logical request (retry decision D1). Callers switch over the three cases; {@code Unknown}
 * means reconcile, never reject.
 */
public sealed interface RequestOutcome {

    /** A reply carried {@code {"data": ...}}. {@code repliedAttempt} is the attempt the reply echoed. */
    record Success(JsonNode data, int repliedAttempt) implements RequestOutcome {
    }

    /** A reply carried {@code {"error": ...}}: a definitive answer from the other portal. */
    record ErrorReply(String code, String message, boolean retryable, int repliedAttempt)
            implements RequestOutcome {

        static ErrorReply of(MessageError error, int repliedAttempt) {
            return new ErrorReply(error.code(), error.message(), error.retryable(), repliedAttempt);
        }
    }

    /**
     * No reply to any attempt. The write may or may not have happened, so keep the order or payment open and
     * reconcile it.
     */
    record Unknown(int attemptsSent) implements RequestOutcome {
    }
}
