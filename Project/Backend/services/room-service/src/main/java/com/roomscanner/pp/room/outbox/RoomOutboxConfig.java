package com.roomscanner.pp.room.outbox;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.autoconfigure.PpMessagingProperties;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.messaging.outbox.ShardedOutbox;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import com.roomscanner.pp.room.shard.RoomDatabases;
import com.roomscanner.pp.room.shard.ShardRoutingDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Room Service's outbox, wired by {@code pp-messaging} ({@link ShardedOutbox}, its README "A sharded service").
 * The library's own set-up ({@code pp.messaging.outbox.enabled}) is for one database and stays off here.
 */
@Configuration
class RoomOutboxConfig {

    @Bean
    OutboxWriter outboxWriter(ShardRoutingDataSource shards, EnvelopeCodec codec) {
        return ShardedOutbox.writer(shards, codec);
    }

    @Bean
    OutboxRelayScheduler outboxRelays(RoomDatabases databases, EnvelopeSender sender, PpMessagingProperties properties) {
        return ShardedOutbox.relays(databases.shards(), sender, properties.getOutbox());
    }
}
