package com.roomscanner.pp.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.booking.shard.BookingDatabaseProperties;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/**
 * The whole path: a room.upserted envelope in the Room Service's shape on pp.room.events, through a real Kafka,
 * the listener and the projector, into the directory and the branch's shard.
 */
@SpringBootTest(properties = "eureka.client.enabled=false")
class RoomEventsKafkaTest extends BookingDatabasesTestSupport {

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    static {
        KAFKA.start();
    }

    @Autowired
    private BookingDatabases databases;

    @Autowired
    private ShardRouter router;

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
    }

    @Test
    void aRoomEventFromTheRoomServiceFillsTheDirectoryAndTheSnapshotAndAnOlderOneChangesNothing() {
        UUID room = UUID.randomUUID();
        UUID marker = UUID.randomUUID();
        UUID branch = UUID.randomUUID();

        publish(room, roomEvent(room, branch, "Deluxe Double", 4, 2));
        awaitName(room, "Deluxe Double");
        assertThat(router.shardForRoom(room)).isEqualTo(router.assignShard(branch));

        // The topic has one partition, so once the marker room is stored the older event before it has been handled.
        publish(room, roomEvent(room, branch, "Old name", 9, 1));
        publish(marker, roomEvent(marker, branch, "Marker", 1, 1));
        awaitName(marker, "Marker");
        assertThat(snapshot(room)).containsEntry("name", "Deluxe Double").containsEntry("quantity", 4);

        publish(room, roomEvent(room, branch, "Deluxe Double River View", 5, 3));
        awaitName(room, "Deluxe Double River View");
        assertThat(snapshot(room)).containsEntry("quantity", 5).containsEntry("source_version", 3L);
    }

    @Test
    void inactiveSnapshotOverridesBookableFlagAndSurvivesStaleAndDuplicateEvents() {
        UUID room = UUID.randomUUID();
        UUID branch = UUID.randomUUID();
        UUID marker = UUID.randomUUID();
        String active = roomEvent(room, branch, "Active", 4, 1);
        publish(room, active);
        awaitName(room, "Active");
        assertThat(snapshot(room)).containsEntry("bookable", true);

        // A full snapshot with a stale flag, not a separate archive event contract.
        String archived = roomEvent(room, branch, "Archived", 4, 2, "ARCHIVED");
        publish(room, archived);
        publish(room, archived);
        publish(room, active);
        publish(marker, roomEvent(marker, branch, "Marker", 1, 1));
        awaitName(marker, "Marker");

        assertThat(snapshot(room)).containsEntry("source_version", 2L)
                .containsEntry("status", "ARCHIVED").containsEntry("bookable", false);
    }

    private void awaitName(UUID room, String name) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(
                () -> assertThat(snapshot(room)).containsEntry("name", name));
    }

    private Map<String, Object> snapshot(UUID room) {
        try {
            return databases.shard(router.shardForRoom(room)).queryForMap(
                    "SELECT name, quantity, source_version, status, bookable FROM room_snapshot WHERE room_id = ?", room);
        } catch (RuntimeException notThereYet) {
            return Map.of();
        }
    }

    // Same field names as RoomUpserted in the Room Service (M2-04), with the fields Booking does not read.
    private String roomEvent(UUID room, UUID branch, String name, int quantity, long sourceVersion) {
        return roomEvent(room, branch, name, quantity, sourceVersion, "ACTIVE");
    }

    private String roomEvent(UUID room, UUID branch, String name, int quantity, long sourceVersion, String status) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("roomId", room);
        payload.put("branchId", branch);
        payload.put("providerId", UUID.randomUUID());
        payload.put("countryCode", "VN");
        payload.put("cityCode", "HCM");
        payload.put("branchAddress", "1 Nguyen Hue");
        payload.put("timezone", "Asia/Ho_Chi_Minh");
        payload.put("name", name);
        payload.put("description", "A room");
        payload.put("roomType", "DOUBLE");
        payload.put("capacity", 2);
        payload.put("quantity", quantity);
        payload.put("pricePerNight", Map.of("amount", 1_200_000, "currency", "VND"));
        payload.put("availableFrom", "2027-01-01");
        payload.put("availableUntil", null);
        payload.put("bookable", true);
        payload.put("status", status);
        payload.put("amenities", List.of("WIFI"));
        payload.put("images", List.of());
        payload.put("sourceVersion", sourceVersion);
        payload.put("updatedAt", "2026-12-16T09:00:00Z");
        return codec.encode(MessageEnvelope.event("room.upserted", UUID.randomUUID().toString(), payload));
    }

    private void publish(UUID room, String json) {
        Properties config = new Properties();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(config)) {
            producer.send(new ProducerRecord<>("pp.room.events", room.toString(), json));
            producer.flush();
        }
    }
}
