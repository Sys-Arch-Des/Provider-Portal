package com.roomscanner.pp.room.shard;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs work in one transaction on one country's shard. Every use of the Room shards goes through here. */
@Component
public class Shards {

    private final Set<String> countries;
    private final TransactionTemplate readOnly;
    private final TransactionTemplate readWrite;

    public Shards(RoomDatabases databases, PlatformTransactionManager transactions) {
        this.countries = databases.shards().keySet();
        this.readWrite = new TransactionTemplate(transactions);
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
    }

    public Set<String> countries() {
        return countries;
    }

    public <T> T read(String country, Supplier<T> work) {
        return ShardContext.on(country, () -> run(readOnly, work));
    }

    public <T> T write(String country, Supplier<T> work) {
        return ShardContext.on(country, () -> run(readWrite, work));
    }

    /**
     * Throws what went wrong in the work itself. When a shard stops answering, the rollback fails too, and Spring would
     * throw that error instead, which no longer says that the database is unavailable.
     */
    private static <T> T run(TransactionTemplate transaction, Supplier<T> work) {
        var failure = new AtomicReference<RuntimeException>();
        try {
            return transaction.execute(status -> {
                try {
                    return work.get();
                } catch (RuntimeException e) {
                    failure.set(e);
                    throw e;
                }
            });
        } catch (RuntimeException e) {
            RuntimeException first = failure.get();
            if (first == null || first == e) {
                throw e;
            }
            first.addSuppressed(e);
            throw first;
        }
    }
}
