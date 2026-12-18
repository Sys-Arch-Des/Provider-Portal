package com.roomscanner.pp.room.outbox;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.autoconfigure.PpMessagingProperties;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import com.roomscanner.pp.room.shard.RoomDatabases;
import com.roomscanner.pp.room.shard.ShardRoutingDataSource;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The sharded wiring of the {@code pp-messaging} outbox (its README, "A sharded service"). The library's own set-up
 * ({@code pp.messaging.outbox.enabled}) is for one database and stays off here. The tables are created in every
 * shard by {@link RoomDatabases}.
 */
@Configuration
class RoomOutboxConfig {

    /**
     * One writer for all shards. It writes through the routing data source, which is the one the JPA transaction
     * holds a connection on, so the row lands in the same transaction and shard as the room or branch.
     */
    @Bean
    OutboxWriter outboxWriter(ShardRoutingDataSource shards, EnvelopeCodec codec) {
        return new OutboxWriter(new JdbcTemplate(shards), codec);
    }

    /** One relay per shard, each on its own thread, so a stalled shard does not delay the other. */
    @Bean
    OutboxRelayScheduler outboxRelays(RoomDatabases databases, EnvelopeSender sender, PpMessagingProperties properties) {
        PpMessagingProperties.Outbox outbox = properties.getOutbox();
        List<OutboxRelay> relays = databases.shards().values().stream()
                .map(shard -> new OutboxRelay(new JdbcTemplate(shard),
                        new TransactionTemplate(new DataSourceTransactionManager(shard)), sender,
                        outbox.getBatchSize(), outbox.getSendTimeout()))
                .toList();
        return new OutboxRelayScheduler(relays, outbox.getPollInterval());
    }
}
