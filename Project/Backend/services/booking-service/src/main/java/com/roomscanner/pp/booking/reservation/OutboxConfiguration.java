package com.roomscanner.pp.booking.reservation;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.messaging.autoconfigure.PpMessagingProperties;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
class OutboxConfiguration {

    /**
     * Publishes the outbox of every shard, each on its own thread. Built here and not by an {@code OutboxShards} bean:
     * that needs one routing DataSource, and Booking picks its shard by hand. BookingDatabases creates the tables.
     */
    @Bean
    OutboxRelayScheduler outboxRelays(BookingDatabases databases, EnvelopeSender sender, PpMessagingProperties messaging) {
        var outbox = messaging.getOutbox();
        var relays = databases.shardIds().stream().map(databases::shard)
                .map(shard -> new OutboxRelay(shard,
                        new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource())), sender,
                        outbox.getBatchSize(), outbox.getSendTimeout()))
                .toList();
        return new OutboxRelayScheduler(relays, outbox.getPollInterval(), outbox.getPublishedRetentionDays());
    }
}
