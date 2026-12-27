package com.roomscanner.pp.room.shard;

import java.util.function.Supplier;

/** The country whose shard the current thread is working on. Set only by {@link Shards}. */
final class ShardContext {

    private static final ThreadLocal<String> COUNTRY = new ThreadLocal<>();

    private ShardContext() {
    }

    static String current() {
        return COUNTRY.get();
    }

    static <T> T on(String country, Supplier<T> work) {
        if (COUNTRY.get() != null) {
            throw new IllegalStateException(
                    "Already working on shard " + COUNTRY.get() + "; one transaction can't use a second shard");
        }
        COUNTRY.set(country);
        try {
            return work.get();
        } finally {
            COUNTRY.remove();
        }
    }
}
