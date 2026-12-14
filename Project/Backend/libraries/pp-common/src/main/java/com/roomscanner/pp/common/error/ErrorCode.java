package com.roomscanner.pp.common.error;

/**
 * Error codes shared by every PP service, from the PP API contract v0.5 §1.2.
 * Used in REST error bodies and in Kafka reply errors.
 */
public enum ErrorCode {
    VALIDATION_ERROR(false),
    FORBIDDEN(false),
    UNSUPPORTED_MESSAGE_TYPE(false),
    IDEMPOTENCY_CONFLICT(false),
    TEMPORARILY_UNAVAILABLE(true);

    private final boolean retryable;

    ErrorCode(boolean retryable) {
        this.retryable = retryable;
    }

    /** Whether the caller may resend the same request (contract §1.3). */
    public boolean retryable() {
        return retryable;
    }
}
