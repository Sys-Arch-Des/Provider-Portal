package com.roomscanner.pp.messaging.sample;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.autoconfigure.PpKafkaClients;
import com.roomscanner.pp.messaging.inbox.InboxDeduplicator;
import com.roomscanner.pp.messaging.outbox.OutboxRelay;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.messaging.requestreply.KafkaEnvelopeSender;
import com.roomscanner.pp.messaging.schema.MessagingSchema;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * The whole path a room event takes, on real Kafka 4.1.1 and Postgres 17: a "room service" writes the event in the
 * transaction of its change, the relay publishes it, a "search service" consumes it and handles it once, even when
 * Kafka delivers it twice. This is also the sample the README follows.
 */
@Testcontainers
class OutboxToInboxKafkaTest {

    private static final String TOPIC = "pp.room.events";

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final EnvelopeCodec CODEC = new EnvelopeCodec();

    private static PpKafkaClients clients;
    private static KafkaMessageListenerContainer<String, String> searchListener;

    // room service side: its database, the writer for it and the relay that publishes from it
    private static JdbcTemplate roomDb;
    private static TransactionTemplate roomTransaction;
    private static OutboxWriter outbox;
    private static OutboxRelayScheduler relays;

    // search service side: its own database for the inbox, and what its handler did
    private static InboxDeduplicator inbox;
    private static final List<String> handled = new CopyOnWriteArrayList<>();
    private static final List<String> received = new CopyOnWriteArrayList<>();
    /** Added after the inbox call returned, so a test waiting on it has seen the handler run or be skipped. */
    private static final List<String> processed = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void startBothServices() throws Exception {
        Properties admin = new Properties();
        admin.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (Admin client = Admin.create(admin)) {
            client.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1))).all().get();
        }
        KafkaProperties properties = new KafkaProperties();
        properties.setBootstrapServers(List.of(KAFKA.getBootstrapServers()));
        properties.getConsumer().setAutoOffsetReset("earliest");
        clients = new PpKafkaClients(properties, null, Duration.ofSeconds(5));

        DataSource roomSource = newDatabase("room_service");
        MessagingSchema.migrate(roomSource);
        roomDb = new JdbcTemplate(roomSource);
        roomTransaction = new TransactionTemplate(new DataSourceTransactionManager(roomSource));
        outbox = new OutboxWriter(roomDb, CODEC);
        relays = new OutboxRelayScheduler(List.of(new OutboxRelay(roomDb, roomTransaction,
                new KafkaEnvelopeSender(clients.template()), 100, Duration.ofSeconds(10))), Duration.ofSeconds(1));

        DataSource searchSource = newDatabase("search_service");
        MessagingSchema.migrate(searchSource);
        inbox = new InboxDeduplicator(new JdbcTemplate(searchSource),
                new TransactionTemplate(new DataSourceTransactionManager(searchSource)));

        ContainerProperties container = new ContainerProperties(TOPIC);
        container.setGroupId("rs.pp.search-" + UUID.randomUUID());
        container.setMessageListener((MessageListener<String, String>) record -> {
            MessageEnvelope<JsonNode> envelope = CODEC.decode(record.value());
            received.add(envelope.messageId());
            inbox.processOnce("search-service", envelope, () -> handled.add(envelope.payload().get("roomId").asText()));
            processed.add(envelope.messageId());
        });
        searchListener = new KafkaMessageListenerContainer<>(clients.consumerFactory(), container);
        searchListener.start();
    }

    @AfterAll
    static void stop() {
        searchListener.stop();
        clients.destroy();
    }

    private static DataSource newDatabase(String name) throws Exception {
        try (var admin = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .getConnection(); var statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        String url = POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
    }

    @Test
    void aRoomEventWrittenWithTheChangeReachesTheConsumerAndIsHandledOnceEvenWhenDeliveredTwice() throws Exception {
        // 1. the room service saves a room and its event in one transaction
        MessageEnvelope<Map<String, String>> event = roomTransaction.execute(status ->
                outbox.enqueueEvent(TOPIC, "room-42", "room.upserted", Map.of("roomId", "room-42")));

        // 2. the relay publishes it; the search service handles it
        relays.runOnce();
        waitUntil(() -> processed.size() >= 1);
        assertThat(handled).containsExactly("room-42");
        assertThat(received).containsExactly(event.messageId());

        // 3. Kafka delivers it a second time (here: the relay crashed before it could mark the row published)
        roomDb.update("UPDATE outbox_event SET published_at = NULL WHERE event_id = ?::uuid", event.messageId());
        relays.runOnce();
        waitUntil(() -> processed.size() >= 2);

        assertThat(received).as("the broker delivered it twice, with the same messageId")
                .containsExactly(event.messageId(), event.messageId());
        assertThat(handled).as("but the handler ran once").containsExactly("room-42");
    }
}
