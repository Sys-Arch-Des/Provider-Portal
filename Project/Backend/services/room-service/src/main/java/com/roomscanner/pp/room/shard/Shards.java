package com.roomscanner.pp.room.shard;

import java.util.Set;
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
        return ShardContext.on(country, () -> readOnly.execute(status -> work.get()));
    }

    public <T> T write(String country, Supplier<T> work) {
        return ShardContext.on(country, () -> readWrite.execute(status -> work.get()));
    }
}
