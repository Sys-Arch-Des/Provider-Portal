package com.roomscanner.pp.messaging.autoconfigure;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.inbox.InboxDeduplicator;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.outbox.OutboxShards;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import com.roomscanner.pp.messaging.schema.MessagingSchema;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Outbox, inbox and relay for a service with ONE database, switched on with {@code pp.messaging.outbox.enabled=true}.
 * It backs off when there is not exactly one DataSource, and when the service declares {@link OutboxShards}: a
 * {@code @Primary} routing DataSource counts as one, so that bean is what keeps a sharded service on
 * {@link PpMessagingShardedOutboxAutoConfiguration}.
 */
@AutoConfiguration(after = {PpMessagingAutoConfiguration.class, DataSourceAutoConfiguration.class,
        DataSourceTransactionManagerAutoConfiguration.class, JdbcTemplateAutoConfiguration.class})
@ConditionalOnClass({JdbcTemplate.class, Flyway.class})
@ConditionalOnProperty(prefix = "pp.messaging.outbox", name = "enabled", havingValue = "true")
@ConditionalOnSingleCandidate(DataSource.class)
@ConditionalOnBean({JdbcTemplate.class, PlatformTransactionManager.class, EnvelopeSender.class})
@ConditionalOnMissingBean(OutboxShards.class)
public class PpMessagingPersistenceAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    OutboxWriter outboxWriter(JdbcTemplate jdbc, EnvelopeCodec codec) {
        return new OutboxWriter(jdbc, codec);
    }

    @Bean
    @ConditionalOnMissingBean
    InboxDeduplicator inboxDeduplicator(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new InboxDeduplicator(jdbc, new TransactionTemplate(transactions));
    }

    @Bean
    @ConditionalOnMissingBean
    OutboxRelay outboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactions, EnvelopeSender sender,
                            PpMessagingProperties properties) {
        PpMessagingProperties.Outbox outbox = properties.getOutbox();
        return new OutboxRelay(jdbc, new TransactionTemplate(transactions), sender, outbox.getBatchSize(), outbox.getSendTimeout());
    }

    @Bean
    @ConditionalOnMissingBean
    OutboxRelayScheduler outboxRelayScheduler(OutboxRelay relay, PpMessagingProperties properties) {
        PpMessagingProperties.Outbox outbox = properties.getOutbox();
        return new OutboxRelayScheduler(List.of(relay), outbox.getPollInterval(), outbox.getPublishedRetentionDays());
    }

    /** Runs the library's migration once all beans exist, before the scheduler's first tick. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "pp.messaging.outbox", name = "migrate-schema", havingValue = "true", matchIfMissing = true)
    static class SchemaConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "ppMessagingSchemaMigrator")
        SmartInitializingSingleton ppMessagingSchemaMigrator(JdbcTemplate jdbc) {
            return () -> MessagingSchema.migrate(jdbc.getDataSource());
        }
    }
}
