package com.roomscanner.pp.booking.shard;

/** The directory names a shard this instance has no database for (maps to TEMPORARILY_UNAVAILABLE, retryable). */
public class ShardUnavailableException extends RuntimeException {

    public ShardUnavailableException(ShardId shard) {
        super("Booking shard " + shard.value() + " is in the directory but not configured on this instance");
    }
}
