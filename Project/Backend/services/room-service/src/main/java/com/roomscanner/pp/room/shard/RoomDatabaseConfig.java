package com.roomscanner.pp.room.shard;

import com.roomscanner.pp.messaging.outbox.OutboxShards;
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

    /**
     * The shards for {@code pp-messaging}'s sharded outbox: it creates the outbox tables in each shard, one writer over
     * the router and one relay per shard.
     */
    @Bean
    OutboxShards outboxShards(ShardRoutingDataSource routing, RoomDatabases databases) {
        return new OutboxShards(routing, databases.shards());
    }

    @Bean
    DataSource directoryDataSource(RoomDatabases databases) {
        return databases.directory();
    }
}
