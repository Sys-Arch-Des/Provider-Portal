package com.roomscanner.pp.messaging.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.inbox.InboxDeduplicator;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class PpMessagingPersistenceAutoConfigurationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    private final List<String> sentKeys = new CopyOnWriteArrayList<>();
    private final EnvelopeSender sender = (topic, key, json) -> {
        sentKeys.add(key);
        return CompletableFuture.completedFuture(null);
    };

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceTransactionManagerAutoConfiguration.class,
                        JdbcTemplateAutoConfiguration.class, PpMessagingPersistenceAutoConfiguration.class))
                .withBean(EnvelopeCodec.class, EnvelopeCodec::new)
                .withBean(EnvelopeSender.class, () -> sender)
                .withBean(PpMessagingProperties.class, PpMessagingProperties::new)
                .withBean("shard", DataSource.class, PpMessagingPersistenceAutoConfigurationTest::newDataSource);
    }

    private static DataSource newDataSource() {
        return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    @Test
    void nothingIsCreatedUnlessTheServiceOptsIn() {
        runner().run(context -> assertThat(context).doesNotHaveBean(OutboxWriter.class).doesNotHaveBean(OutboxRelayScheduler.class));
    }

    @Test
    void whenOptedInTheTablesAreCreatedAndAnEventIsPublished() {
        runner().withPropertyValues("pp.messaging.outbox.enabled=true", "pp.messaging.outbox.poll-interval=100ms").run(context -> {
            assertThat(context).hasSingleBean(OutboxWriter.class).hasSingleBean(InboxDeduplicator.class)
                    .hasSingleBean(OutboxRelay.class).hasSingleBean(OutboxRelayScheduler.class);
            TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            transaction.executeWithoutResult(status ->
                    context.getBean(OutboxWriter.class).enqueueEvent("pp.room.events", "room-9", "room.upserted", Map.of()));

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (sentKeys.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }

            assertThat(sentKeys).containsExactly("room-9");
            assertThat(context.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT count(*) FROM outbox_event WHERE published_at IS NOT NULL", Integer.class)).isEqualTo(1);
        });
    }

    @Test
    void aServiceWithTwoDataSourcesGetsNoDefaultRelay() {
        runner().withPropertyValues("pp.messaging.outbox.enabled=true")
                .withBean("second", DataSource.class, PpMessagingPersistenceAutoConfigurationTest::newDataSource)
                .run(context -> assertThat(context).doesNotHaveBean(OutboxRelayScheduler.class));
    }
}
