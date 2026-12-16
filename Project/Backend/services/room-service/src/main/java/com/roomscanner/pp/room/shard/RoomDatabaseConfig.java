package com.roomscanner.pp.room.shard;

import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
class RoomDatabaseConfig {

    @Bean
    RoomDatabases roomDatabases(RoomDatabaseProperties properties) {
        return new RoomDatabases(properties);
    }

    /** The data source of JPA: the shards behind one router. */
    @Bean
    @Primary
    ShardRoutingDataSource shardDataSource(RoomDatabases databases) {
        return new ShardRoutingDataSource(databases.shards());
    }

    @Bean
    DataSource directoryDataSource(RoomDatabases databases) {
        return databases.directory();
    }
}
