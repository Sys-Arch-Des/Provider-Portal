package com.roomscanner.pp.account;

import com.roomscanner.pp.messaging.autoconfigure.PpMessagingProperties;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
class OutboxConfiguration {

    /**
     * Publishes the outbox of both shards, each on its own thread (M2-67). Built here and not by an
     * {@code OutboxShards} bean, as in the Booking Service: that needs one routing DataSource, and this service picks
     * its shard by hand. {@link AccountDatabaseMigrator} creates the tables.
     */
    @Bean
    OutboxRelayScheduler outboxRelays(AccountShardDataSources shards, EnvelopeSender sender,
                                      PpMessagingProperties messaging) {
        var outbox = messaging.getOutbox();
        var relays = shards.byDestination().values().stream()
                .map(shard -> new OutboxRelay(new JdbcTemplate(shard),
                        new TransactionTemplate(new JdbcTransactionManager(shard)), sender, outbox.getBatchSize(),
                        outbox.getSendTimeout()))
                .toList();
        return new OutboxRelayScheduler(relays, outbox.getPollInterval(), outbox.getPublishedRetentionDays());
    }
}
