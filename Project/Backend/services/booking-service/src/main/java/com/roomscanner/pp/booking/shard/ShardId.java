package com.roomscanner.pp.booking.shard;

public record ShardId(short value) {

    public ShardId {
        if (value < 1) {
            throw new IllegalArgumentException("Shard ids start at 1, got " + value);
        }
    }

    public static ShardId of(int value) {
        if (value < 1 || value > Short.MAX_VALUE) {
            // A plain (short) cast would wrap 65537 around to shard 1.
            throw new IllegalArgumentException("Shard ids run from 1 to " + Short.MAX_VALUE + ", got " + value);
        }
        return new ShardId((short) value);
    }
}
