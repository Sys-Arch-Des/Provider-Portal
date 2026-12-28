package com.roomscanner.pp.account;

import java.util.Map;
import javax.sql.DataSource;

record AccountShardDataSources(Map<String, DataSource> byDestination) {
    AccountShardDataSources(DataSource shard1, DataSource shard2) {
        this(Map.of("shard-1", shard1, "shard-2", shard2));
    }
}
