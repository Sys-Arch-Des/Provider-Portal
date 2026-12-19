package com.roomscanner.pp.messaging.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.inbox.InboxDeduplicator;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.outbox.OutboxShards;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Two shards in one PostgreSQL: the default database ("A") and a second one ("B"). */
@Testcontainers
class PpMessagingShardedOutboxAutoConfigurationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    private static DataSource shardA;
    private static DataSource shardB;

    private final List<String> sentKeys = new CopyOnWriteArrayList<>();
    private final EnvelopeSender sender = (topic, key, json) -> {
        sentKeys.add(key);
        return CompletableFuture.completedFuture(null);
    };

    @BeforeAll
    static void createShards() {
        shardA = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        new JdbcTemplate(shardA).execute("CREATE DATABASE shard_b");
        String urlB = "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/shard_b";
        shardB = new DriverManagerDataSource(urlB, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceTransactionManagerAutoConfiguration.class,
                        JdbcTemplateAutoConfiguration.class, PpMessagingShardedOutboxAutoConfiguration.class,
                        PpMessagingPersistenceAutoConfiguration.class))
                .withBean(EnvelopeCodec.class, EnvelopeCodec::new)
                .withBean(EnvelopeSender.class, () -> sender)
                .withBean(PpMessagingProperties.class, PpMessagingProperties::new);
    }

    /** Shard A stands in for the routing DataSource: the writer must write where the transaction is. */
    private ApplicationContextRunner sharded() {
        return runner().withBean(OutboxShards.class, () -> new OutboxShards(shardA, Map.of("A", shardA, "B", shardB)));
    }

    @Test
    void nothingIsCreatedWithoutOutboxShards() {
        runner().run(context -> assertThat(context).doesNotHaveBean(OutboxWriter.class)
                .doesNotHaveBean(OutboxRelayScheduler.class));
    }

    @Test
    void createsTheTablesInEveryShardAndPublishesFromTheShardOfTheChange() {
        sharded().withPropertyValues("pp.messaging.outbox.poll-interval=100ms").run(context -> {
            assertThat(context).hasSingleBean(OutboxWriter.class).hasSingleBean(OutboxRelayScheduler.class);
            assertThat(outboxRows(shardA)).isZero();
            assertThat(outboxRows(shardB)).isZero();

            new TransactionTemplate(new DataSourceTransactionManager(shardA)).executeWithoutResult(status ->
                    context.getBean(OutboxWriter.class).enqueueEvent("pp.room.events", "room-7", "room.upserted", Map.of()));

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (sentKeys.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertThat(sentKeys).containsExactly("room-7");
            assertThat(new JdbcTemplate(shardA).queryForObject(
                    "SELECT count(*) FROM outbox_event WHERE published_at IS NOT NULL", Integer.class)).isEqualTo(1);
            assertThat(outboxRows(shardB)).isZero();
        });
    }

    @Test
    void theSingleDatabaseOutboxBacksOffEvenWhenEnabled() {
        sharded().withPropertyValues("pp.messaging.outbox.enabled=true").run(context -> assertThat(context)
                .hasSingleBean(OutboxWriter.class).hasSingleBean(OutboxRelayScheduler.class)
                .doesNotHaveBean(OutboxRelay.class).doesNotHaveBean(InboxDeduplicator.class));
    }

    private static int outboxRows(DataSource shard) {
        return new JdbcTemplate(shard).queryForObject("SELECT count(*) FROM outbox_event", Integer.class);
    }
}
