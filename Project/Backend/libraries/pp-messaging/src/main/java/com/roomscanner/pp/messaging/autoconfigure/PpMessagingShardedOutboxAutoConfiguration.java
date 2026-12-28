package com.roomscanner.pp.messaging.autoconfigure;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.outbox.OutboxShards;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import com.roomscanner.pp.messaging.schema.MessagingSchema;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Outbox for a sharded service (Room, Booking), switched on by declaring an {@link OutboxShards} bean. Leave
 * {@code pp.messaging.outbox.enabled} off: that one is for a service with one database, and it backs off when an
 * {@link OutboxShards} bean exists.
 *
 * <ul>
 *   <li>Creates the library's tables in every shard (unless {@code pp.messaging.outbox.migrate-schema=false}).</li>
 *   <li>{@link OutboxWriter}: one writer over the routing DataSource. The service's transaction holds its connection
 *       there, so the event row lands in the same transaction and shard as the change.</li>
 *   <li>{@link OutboxRelayScheduler}: one relay per shard, each on its own thread, so a stalled shard does not delay
 *       the others.</li>
 * </ul>
 */
@AutoConfiguration(after = PpMessagingAutoConfiguration.class, before = PpMessagingPersistenceAutoConfiguration.class)
@ConditionalOnClass({JdbcTemplate.class, Flyway.class})
@ConditionalOnBean({OutboxShards.class, EnvelopeSender.class, EnvelopeCodec.class, PpMessagingProperties.class})
public class PpMessagingShardedOutboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    OutboxWriter outboxWriter(OutboxShards shards, EnvelopeCodec codec) {
        return new OutboxWriter(new JdbcTemplate(shards.routing()), codec);
    }

    /** Migrates every shard first, so the tables exist before the first relay tick and the first write. */
    @Bean
    @ConditionalOnMissingBean
    OutboxRelayScheduler outboxRelayScheduler(OutboxShards shards, EnvelopeSender sender,
                                              PpMessagingProperties properties) {
        PpMessagingProperties.Outbox outbox = properties.getOutbox();
        if (outbox.isMigrateSchema()) {
            shards.shards().values().forEach(MessagingSchema::migrate);
        }
        List<OutboxRelay> relays = shards.shards().values().stream()
                .map(shard -> new OutboxRelay(new JdbcTemplate(shard),
                        new TransactionTemplate(new DataSourceTransactionManager(shard)), sender,
                        outbox.getBatchSize(), outbox.getSendTimeout()))
                .toList();
        return new OutboxRelayScheduler(relays, outbox.getPollInterval(), outbox.getPublishedRetentionDays());
    }
}
