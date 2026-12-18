package com.roomscanner.pp.messaging.outbox;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.autoconfigure.PpMessagingProperties;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import com.roomscanner.pp.messaging.schema.MessagingSchema;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The sharded wiring of the outbox, so every sharded service (Room, Booking) gets the same one instead of its own copy.
 * The library's auto-configuration handles one database; a sharded service calls these two factories from its own
 * {@code @Configuration}.
 *
 * <ul>
 *   <li>{@link #writer}: one writer over the routing DataSource. The JPA transaction holds its connection on the
 *       routing DataSource, so the event row lands in the same transaction and shard as the change.</li>
 *   <li>{@link #relays}: migrates the library's tables in every shard, then one relay per shard, all in one scheduler,
 *       so a stalled shard does not delay the others.</li>
 * </ul>
 */
public final class ShardedOutbox {

    private ShardedOutbox() {
    }

    /** One writer for every shard, used inside the transaction of the change it reports. */
    public static OutboxWriter writer(DataSource routingDataSource, EnvelopeCodec codec) {
        return new OutboxWriter(new JdbcTemplate(routingDataSource), codec);
    }

    /**
     * Migrates {@code pp-messaging}'s tables in each shard and returns the scheduler that relays every shard's outbox.
     * Start it with the application context like any other {@code SmartLifecycle} bean.
     *
     * @param shards    the shard databases, keyed by any identifier (for example the country code)
     * @param sender    publishes to Kafka
     * @param settings  the {@code pp.messaging.outbox.*} settings of the service
     */
    public static <K> OutboxRelayScheduler relays(Map<K, DataSource> shards, EnvelopeSender sender,
                                                  PpMessagingProperties.Outbox settings) {
        shards.values().forEach(MessagingSchema::migrate);
        List<OutboxRelay> relays = shards.values().stream()
                .map(shard -> new OutboxRelay(new JdbcTemplate(shard),
                        new TransactionTemplate(new DataSourceTransactionManager(shard)), sender,
                        settings.getBatchSize(), settings.getSendTimeout()))
                .toList();
        return new OutboxRelayScheduler(relays, settings.getPollInterval());
    }
}
