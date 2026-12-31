package com.roomscanner.pp.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.CannotCreateTransactionException;
import org.testcontainers.kafka.KafkaContainer;

/**
 * What happens to a room event when the projector fails: a database error or a shard this copy does not know is tried
 * again until it works, and data the database refuses, or that hits a bug, is set aside in room_event_failure so the
 * events behind it are still handled. The projector is replaced by one that fails on purpose; everything else (Kafka,
 * listener, error handler, databases) is real.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "booking.room-events.retry.initial=20ms",
        "booking.room-events.retry.max=100ms"})
class RoomEventsRedeliveryTest extends BookingDatabasesTestSupport {

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    static {
        KAFKA.start();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic("pp.room.events", 3, (short) 1))).all().get();
        } catch (Exception e) {
            throw new IllegalStateException("could not create pp.room.events", e);
        }
    }

    private static final Map<String, AtomicInteger> ATTEMPTS = new ConcurrentHashMap<>();

    @TestConfiguration
    static class FailingProjector {

        @Bean
        @Primary
        RoomSnapshotApi failingProjector(RoomSnapshotProjector real) {
            return room -> {
                int attempt = ATTEMPTS.computeIfAbsent(room.name(), name -> new AtomicInteger()).incrementAndGet();
                if (room.name().equals("database down for twelve attempts") && attempt <= 12) {
                    throw new TransientDataAccessResourceException("database down");
                }
                if (room.name().equals("42703")) {
                    throw new UncategorizedSQLException("project room", null, new SQLException("no such column", "42703"));
                }
                if (attempt == 1 && room.name().matches("25006|53100|08006|57P01")) {
                    throw new UncategorizedSQLException("project room", null, new SQLException("write failed", room.name()));
                }
                if (attempt == 1 && room.name().equals("no transaction")) {
                    throw new CannotCreateTransactionException("no connection");
                }
                if (attempt == 1 && room.name().equals("connection lost")) {
                    throw new DataAccessResourceFailureException("connection lost");
                }
                if (room.name().equals("refused by a constraint")) {
                    throw new DataIntegrityViolationException("violates a constraint");
                }
                if (room.name().equals("hits a bug")) {
                    throw new IllegalStateException("a bug in the projector");
                }
                real.apply(room);
            };
        }
    }

    @Autowired
    private BookingDatabases databases;

    @Autowired
    private ShardRouter router;

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    private final EnvelopeCodec codec = new EnvelopeCodec();

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        BookingDatabaseProperties properties = properties();
        registry.add("booking.databases.directory.url", () -> properties.directory().url());
        registry.add("booking.databases.directory.username", () -> properties.directory().username());
        registry.add("booking.databases.directory.password", () -> properties.directory().password());
        for (int i = 0; i < properties.shards().size(); i++) {
            BookingDatabaseProperties.ShardConnection shard = properties.shards().get(i);
            registry.add("booking.databases.shards[%d].id".formatted(i), shard::id);
            registry.add("booking.databases.shards[%d].url".formatted(i), shard::url);
            registry.add("booking.databases.shards[%d].username".formatted(i), shard::username);
            registry.add("booking.databases.shards[%d].password".formatted(i), shard::password);
        }
    }

    @BeforeEach
    void emptyTables() {
        emptyAllTables();
        ATTEMPTS.clear();
    }

    @Test
    void anEventThatFailsMoreOftenThanTheDefaultAllowsBecauseTheDatabaseIsDownIsHandledOnceItWorksAgain() {
        UUID room = UUID.randomUUID();

        publish(room, "database down for twelve attempts");

        await().atMost(Duration.ofSeconds(30)).until(() -> stored(room));
        assertThat(ATTEMPTS.get("database down for twelve attempts").get()).isEqualTo(13);
    }

    @ParameterizedTest
    @ValueSource(strings = {"25006", "53100", "08006", "57P01"}) // read-only, disk full, connection lost, shutdown
    void retriesUncategorizedSqlFailuresUntilTheShardAcceptsWrites(String sqlState) {
        UUID room = UUID.randomUUID();
        publish(room, sqlState);

        await().atMost(Duration.ofSeconds(30)).until(() -> stored(room) || !failures().isEmpty());
        assertThat(failures()).isEmpty();
        assertThat(ATTEMPTS.get(sqlState).get()).isEqualTo(2);
        assertThat(stored(room)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"no transaction", "connection lost"}) // the connection fails at the start, or during a read
    void aLostConnectionIsTriedAgain(String failure) {
        UUID room = UUID.randomUUID();
        publish(room, failure);

        await().atMost(Duration.ofSeconds(30)).until(() -> stored(room) || !failures().isEmpty());
        assertThat(failures()).isEmpty();
    }

    // M2-74: another copy has placed the branch on a shard that was added after this one started.
    @Test
    void anEventForAShardThisCopyDoesNotKnowWaitsAndIsAppliedAfterARestartThatKnowsIt() {
        UUID room = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        databases.directory().update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 99)", branch);

        publish(room, branch, "on a new shard");
        publish(room, branch, "a later event");

        await().atMost(Duration.ofSeconds(30)).until(() -> ATTEMPTS.containsKey("on a new shard")
                && ATTEMPTS.get("on a new shard").get() >= 3);
        assertThat(failures()).isEmpty();
        assertThat(ATTEMPTS).doesNotContainKey("a later event"); // the same room, so the same partition

        listeners.stop();
        // Stands in for the new settings: from here on, the branch's shard is one this copy has.
        databases.directory().update("UPDATE branch_shard_map SET shard_id = 1 WHERE branch_id = ?", branch);
        listeners.start();

        await().atMost(Duration.ofSeconds(30)).until(() -> stored(room) && ATTEMPTS.containsKey("a later event"));
        assertThat(failures()).isEmpty();
    }

    // One reader for all partitions would put these events back at every failed try of the blocked one.
    @Test
    void anEventForAnUnknownShardHoldsBackOnlyItsOwnPartition() {
        UUID blocked = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        databases.directory().update("INSERT INTO branch_shard_map (branch_id, shard_id) VALUES (?, 99)", branch);
        List<UUID> healthy = Stream.generate(UUID::randomUUID).limit(40).toList();

        listeners.stop(); // so the first read finds all events
        publish(0, blocked, branch, "blocked");
        for (int i = 0; i < healthy.size(); i++) {
            publish(1 + i % 2, healthy.get(i), UUID.randomUUID(), "healthy " + i);
        }
        listeners.start();

        await().atMost(Duration.ofSeconds(30)).until(() -> healthy.stream().allMatch(this::stored));
        assertThat(healthy).allSatisfy(room -> assertThat(ATTEMPTS.get("healthy " + healthy.indexOf(room))).hasValue(1));
        await().atMost(Duration.ofSeconds(30)).until(() -> ATTEMPTS.get("blocked").get() >= 3); // still waiting
        assertThat(failures()).isEmpty();

        // Let the event through, so it does not wait into the next test.
        databases.directory().update("UPDATE branch_shard_map SET shard_id = 1 WHERE branch_id = ?", branch);
        await().atMost(Duration.ofSeconds(30)).until(() -> stored(blocked));
    }

    @Test
    void anEventTheDatabaseRefusesIsSetAsideWithItsPayloadAndTheNextOneIsHandled() {
        UUID refused = UUID.randomUUID();
        UUID next = UUID.randomUUID();

        publish(refused, "refused by a constraint");
        publish(next, "the next room");

        await().atMost(Duration.ofSeconds(30)).until(() -> stored(next));
        assertThat(stored(refused)).isFalse();
        assertThat(ATTEMPTS.get("refused by a constraint").get()).isEqualTo(1);
        assertThat(failures()).singleElement().satisfies(failure -> {
            assertThat(failure.get("topic")).isEqualTo("pp.room.events");
            assertThat(failure.get("record_key")).isEqualTo(refused.toString());
            assertThat((String) failure.get("payload")).contains(refused.toString()).contains("refused by a constraint");
            assertThat((String) failure.get("error")).contains("DataIntegrityViolationException");
        });
    }

    @Test
    void aBugInTheCodeSetsTheEventAsideAtOnceInsteadOfStoppingTheEventsBehindIt() {
        UUID buggy = UUID.randomUUID();
        UUID next = UUID.randomUUID();

        publish(buggy, "hits a bug");
        publish(next, "the next room");

        await().atMost(Duration.ofSeconds(30)).until(() -> stored(next));
        assertThat(ATTEMPTS.get("hits a bug").get()).isEqualTo(1);
        assertThat(failures()).singleElement().satisfies(
                failure -> assertThat((String) failure.get("error")).contains("IllegalStateException"));
    }

    @Test
    void aDeterministicSqlErrorIsSetAsideAtOnceInsteadOfBeingRetriedForever() {
        UUID broken = UUID.randomUUID();
        UUID next = UUID.randomUUID();

        publish(broken, "42703");
        publish(next, "the next room");

        await().atMost(Duration.ofSeconds(30)).until(() -> stored(next));
        assertThat(ATTEMPTS.get("42703").get()).isEqualTo(1);
        assertThat(failures()).singleElement().satisfies(failure -> {
            assertThat(failure.get("record_key")).isEqualTo(broken.toString());
            assertThat((String) failure.get("error")).contains("no such column"); // the root cause is recorded
        });
    }

    private List<Map<String, Object>> failures() {
        return databases.directory().queryForList("SELECT topic, record_key, payload, error FROM room_event_failure");
    }

    private boolean stored(UUID room) {
        try {
            return databases.shard(router.shardForRoom(room)).queryForObject(
                    "SELECT count(*) FROM room_snapshot WHERE room_id = ?", Integer.class, room) == 1;
        } catch (RuntimeException notThereYet) {
            return false;
        }
    }

    private void publish(UUID room, String name) {
        publish(room, UUID.randomUUID(), name);
    }

    /** On partition 0, so that the events of one test wait behind each other. */
    private void publish(UUID room, UUID branch, String name) {
        publish(0, room, branch, name);
    }

    private void publish(int partition, UUID room, UUID branch, String name) {
        Map<String, Object> payload = Map.ofEntries(
                Map.entry("roomId", room), Map.entry("branchId", branch), Map.entry("providerId", UUID.randomUUID()),
                Map.entry("timezone", "Asia/Ho_Chi_Minh"), Map.entry("name", name), Map.entry("status", "ACTIVE"),
                Map.entry("capacity", 2), Map.entry("quantity", 3), Map.entry("bookable", true),
                Map.entry("pricePerNight", Map.of("amount", 1_200_000, "currency", "VND")),
                Map.entry("sourceVersion", 1));
        String json = codec.encode(MessageEnvelope.event("room.upserted", UUID.randomUUID().toString(), payload));
        Properties config = new Properties();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(config)) {
            producer.send(new ProducerRecord<>("pp.room.events", partition, room.toString(), json));
            producer.flush();
        }
    }
}
