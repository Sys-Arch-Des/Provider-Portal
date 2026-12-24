package com.roomscanner.pp.booking.quote;

/**
 * A final business answer to a PP-08 request (contract §4.3 steps 2 to 4), for example {@code ROOM_NOT_AVAILABLE}.
 * Throw it before the shard transaction or inside it: nothing is held, and the caller replies with this code as not retryable.
 * A technical failure is never a rejection (contract §8, rule 3); it stays {@code TEMPORARILY_UNAVAILABLE}.
 */
public final class QuoteRejected extends RuntimeException {
    private final String code;

    public QuoteRejected(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
