package com.roomscanner.pp.room.shard;

import java.util.Map;
import javax.sql.DataSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

/**
 * Sends each connection to the shard chosen by {@link Shards}. Hibernate needs a connection at startup to validate the
 * entities, so the first shard is the default until the application context is ready. After that, work without a shard
 * fails instead of silently reaching the wrong country.
 */
public class ShardRoutingDataSource extends AbstractRoutingDataSource implements SmartInitializingSingleton {

    private volatile boolean started;

    public ShardRoutingDataSource(Map<String, DataSource> shards) {
        setTargetDataSources(Map.copyOf(shards));
        setDefaultTargetDataSource(shards.values().iterator().next());
        setLenientFallback(false);
    }

    @Override
    protected Object determineCurrentLookupKey() {
        String country = ShardContext.current();
        if (country == null && started) {
            throw new IllegalStateException("No shard chosen. Run database work through Shards.read or Shards.write");
        }
        return country;
    }

    @Override
    public void afterSingletonsInstantiated() {
        started = true;
    }
}
