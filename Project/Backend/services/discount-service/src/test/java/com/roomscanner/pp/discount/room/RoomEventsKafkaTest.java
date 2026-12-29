package com.roomscanner.pp.discount.room;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.discount.repository.RoomPolicyRepository;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import java.util.List;
import java.util.Map;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * #106 review: how the room-event listener behaves on a real Kafka 4.1.1. A database outage longer than Spring
 * Kafka's default 10 attempts still gives the room its owner; a failure that is not an outage is skipped without
 * blocking the events behind it; bad messages and other event types are dropped; and the group reads from the
 * earliest offset, so an event published before Discount started is applied.
 *
 * <p>{@link FlakyRoomOwners} plays the database: it fails as {@link Faults} says before writing for real. The faults
 * live in their own bean because {@code RoomOwners} is a transactional proxy, so its fields cannot be read from here.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "discount.responder.enabled=false",
        "discount.room-events.retry.initial=20ms",
        "discount.room-events.retry.max=100ms",
        // A refused connection fails after 1 s instead of Hikari's default 30 s, so the outage test stays short.
        "spring.datasource.hikari.connection-timeout=1000"
})
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RoomEventsKafkaTest {

    private static final String ROOM_EVENTS = "pp.room.events";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.1");

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    private static final UUID EARLY_ROOM = UUID.randomUUID();
    private static final UUID EARLY_OWNER = UUID.randomUUID();

    /** Runs before the Spring context starts, so the listener's group has no offset yet when this event is sent. */
    @BeforeAll
    static void createTopicAndPublishBeforeDiscountStarts() throws Exception {
        try (Admin admin = Admin.create(Map.<String, Object>of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(ROOM_EVENTS, 1, (short) 1))).all().get();
        }
        send(EARLY_ROOM.toString(), roomEvent("room.upserted", EARLY_ROOM, EARLY_OWNER, 1));
    }

    @Autowired
    Faults faults;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        faults.outagesLeft.set(0);
        faults.killsLeft.set(0);
        faults.brokenRooms.clear();
        faults.attempts.clear();
    }

    @Test
    void anEventPublishedBeforeDiscountStartedIsRead() throws Exception {
        awaitOwner(EARLY_ROOM, EARLY_OWNER);
    }

    @Test
    void aDatabaseOutageLongerThanTenAttemptsStillGivesTheRoomItsOwner() throws Exception {
        UUID room = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        faults.outagesLeft.set(15);

        send(room.toString(), roomEvent("room.upserted", room, owner, 1));

        awaitOwner(room, owner);
        assertThat(faults.attempts.get(room).get()).isEqualTo(16); // 15 failed, then written
    }

    @Test
    void aConnectionLostInTheMiddleOfAnEventIsRetried() throws Exception {
        UUID room = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        faults.killsLeft.set(3);

        send(room.toString(), roomEvent("room.upserted", room, owner, 1));

        awaitOwner(room, owner);
        assertThat(faults.attempts.get(room).get()).isEqualTo(4); // 3 connections lost, then written
    }

    @Test
    void aDatabaseThatRefusesConnectionsIsRetriedUntilItIsBack(CapturedOutput output) throws Exception {
        UUID room = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        try (Connection admin = adminConnection(); Statement sql = admin.createStatement()) {
            sql.execute("ALTER DATABASE " + postgres.getDatabaseName() + " ALLOW_CONNECTIONS false");
            sql.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '"
                    + postgres.getDatabaseName() + "' AND pid <> pg_backend_pid()");
            try {
                send(room.toString(), roomEvent("room.upserted", room, owner, 1));
                // At least one try must fail while the database is closed, or this test proves nothing.
                awaitOutput(output, "not applied yet, database unavailable");
            } finally {
                sql.execute("ALTER DATABASE " + postgres.getDatabaseName() + " ALLOW_CONNECTIONS true");
            }
        }

        awaitOwner(room, owner);
    }

    @Test
    void aFailureThatIsNotAnOutageIsSkippedAndTheNextEventStillArrives(CapturedOutput output) throws Exception {
        UUID broken = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        faults.brokenRooms.add(broken);

        send(broken.toString(), roomEvent("room.upserted", broken, owner, 1));
        send(next.toString(), roomEvent("room.upserted", next, owner, 1));

        awaitOwner(next, owner);
        assertThat(ownerOf(broken)).isEmpty();
        assertThat(faults.attempts.get(broken).get()).isOne(); // not retried
        awaitOutput(output, "Skipped room event");
        assertThat(output.getAll()).doesNotContain("database unavailable"); // not called an outage
    }

    @Test
    void badMessagesAndOtherEventTypesAreDroppedAndDoNotBlockTheRoomEvents() throws Exception {
        UUID branchRoom = UUID.randomUUID();
        UUID room = UUID.randomUUID();
        UUID owner = UUID.randomUUID();

        send("x", "not an envelope");
        send(room.toString(), new EnvelopeCodec().encode(MessageEnvelope.event("room.upserted", Map.of(
                "roomId", room.toString(), "sourceVersion", 1)))); // no providerId
        // Another event type with the same fields must not set an owner.
        send(branchRoom.toString(), roomEvent("branch.upserted", branchRoom, UUID.randomUUID(), 1));
        send(room.toString(), roomEvent("room.upserted", room, owner, 2));

        awaitOwner(room, owner);
        assertThat(ownerOf(branchRoom)).isEmpty();
        assertThat(faults.attempts).doesNotContainKey(branchRoom);
    }

    /** #201: Room Service archives with a room.upserted whose status is not ACTIVE, as Search reads it. */
    @Test
    void anArchiveEventRemovesTheRoomsPackage() throws Exception {
        UUID room = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        send(room.toString(), roomEvent("room.upserted", room, owner, 1));
        awaitOwner(room, owner);
        UUID pkg = UUID.randomUUID();
        jdbc.update("INSERT INTO discount_package (package_id, provider_id, name, discount_percent) VALUES (?, ?, 'A', 10)",
                pkg, owner);
        jdbc.update("INSERT INTO room_policy (room_id, package_id, provider_id) VALUES (?, ?, ?)", room, pkg, owner);

        send(room.toString(), roomEvent("room.upserted", room, owner, 2, "ARCHIVED"));

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (policiesOn(room) > 0 && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(policiesOn(room)).isZero();
        assertThat(jdbc.queryForObject("SELECT archived FROM room_owner WHERE room_id = ?", Boolean.class, room)).isTrue();
    }

    @Test
    void aRoomEventWithoutAStatusIsDropped() throws Exception {
        UUID room = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        send(room.toString(), new EnvelopeCodec().encode(MessageEnvelope.event("room.upserted", Map.of(
                "roomId", room.toString(), "providerId", owner.toString(), "sourceVersion", 1)))); // no status
        send(room.toString(), roomEvent("room.upserted", room, owner, 2));

        awaitOwner(room, owner);
        assertThat(jdbc.queryForObject("SELECT source_version FROM room_owner WHERE room_id = ?", Long.class, room))
                .isEqualTo(2);
        // #201 review: the event without a status never reached the database, so only the second one was written.
        assertThat(faults.attempts.get(room).get()).isOne();
    }

    // ---- Helpers ----

    private int policiesOn(UUID room) {
        return jdbc.queryForObject("SELECT count(*) FROM room_policy WHERE room_id = ?", Integer.class, room);
    }

    /** A superuser connection to the maintenance database, so the test database can be closed and reopened. */
    private static Connection adminConnection() throws Exception {
        String url = postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/postgres");
        return DriverManager.getConnection(url, postgres.getUsername(), postgres.getPassword());
    }

    private static String roomEvent(String type, UUID room, UUID owner, long version) {
        return roomEvent(type, room, owner, version, "ACTIVE");
    }

    private static String roomEvent(String type, UUID room, UUID owner, long version, String status) {
        return new EnvelopeCodec().encode(MessageEnvelope.event(type, Map.of(
                "roomId", room.toString(), "providerId", owner.toString(), "branchId", UUID.randomUUID().toString(),
                "name", "Double", "status", status, "sourceVersion", version)));
    }

    private static void send(String key, String value) throws Exception {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(properties)) {
            producer.send(new ProducerRecord<>(ROOM_EVENTS, key, value)).get(10, TimeUnit.SECONDS);
        }
    }

    private List<UUID> ownerOf(UUID room) {
        return jdbc.queryForList("SELECT provider_id FROM room_owner WHERE room_id = ?", UUID.class, room);
    }

    private static void awaitOutput(CapturedOutput output, String text) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!output.getAll().contains(text) && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(output.getAll()).as("logged: %s", text).contains(text);
    }

    private void awaitOwner(UUID room, UUID expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            try {
                if (ownerOf(room).equals(List.of(expected))) {
                    return;
                }
            } catch (DataAccessException e) {
                // Just after the database reopens, Hikari can still be backing off before its next connection.
            }
            Thread.sleep(100);
        }
        throw new AssertionError("room " + room + " did not get owner " + expected + " within 30 s");
    }

    /** What the simulated database does next, and how often each room was tried. */
    static class Faults {

        final AtomicInteger outagesLeft = new AtomicInteger();
        final Set<UUID> brokenRooms = ConcurrentHashMap.newKeySet();
        final Map<UUID, AtomicInteger> attempts = new ConcurrentHashMap<>();
        /** Real connection losses: the backend serving the event's transaction is terminated inside it. */
        final AtomicInteger killsLeft = new AtomicInteger();
    }

    /** {@link RoomOwners} that fails like a database outage, or like a bug for some rooms, before writing. */
    static class FlakyRoomOwners extends RoomOwners {

        private final Faults faults;
        private final JdbcTemplate jdbc;

        FlakyRoomOwners(JdbcTemplate jdbc, RoomPolicyRepository policies, Faults faults) {
            super(jdbc, policies);
            this.jdbc = jdbc;
            this.faults = faults;
        }

        @Override
        public boolean apply(UUID roomId, UUID providerId, long sourceVersion, boolean active) {
            faults.attempts.computeIfAbsent(roomId, id -> new AtomicInteger()).incrementAndGet();
            if (faults.outagesLeft.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                throw new CannotGetJdbcConnectionException("simulated outage");
            }
            if (faults.killsLeft.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                // As in the #189 review: the connection dies mid-transaction, so the rollback fails too and Spring
                // reports JpaSystemException ("Application exception overridden by rollback exception").
                jdbc.queryForObject("SELECT pg_terminate_backend(pg_backend_pid())", Boolean.class);
            }
            if (faults.brokenRooms.contains(roomId)) {
                throw new IllegalStateException("simulated bug");
            }
            return super.apply(roomId, providerId, sourceVersion, active);
        }
    }

    @TestConfiguration
    static class FlakyDatabase {

        @Bean
        Faults faults() {
            return new Faults();
        }

        @Bean
        @Primary
        FlakyRoomOwners flakyRoomOwners(JdbcTemplate jdbc, RoomPolicyRepository policies, Faults faults) {
            return new FlakyRoomOwners(jdbc, policies, faults);
        }
    }
}
