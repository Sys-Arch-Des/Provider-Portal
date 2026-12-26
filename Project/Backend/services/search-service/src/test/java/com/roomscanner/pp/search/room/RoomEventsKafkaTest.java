package com.roomscanner.pp.search.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/** Room events in the Room Service's shape, through a real Kafka, into the search databases. */
@SpringBootTest(properties = {"eureka.client.enabled=false", "search.room-events.retry.initial=100ms",
        "search.room-events.retry.max=500ms", "search.databases.retry-interval=1h"})
class RoomEventsKafkaTest extends SearchDatabasesTestSupport {

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    static {
        KAFKA.start();
    }

    @Autowired
    private SearchDatabases databases;

    @Autowired
    private SearchShardRouter router;

    private final EnvelopeCodec codec = new EnvelopeCodec();

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        register(registry, "search.databases.directory", properties().directory());
        properties().countries().forEach((country, connection) ->
                register(registry, "search.databases.countries." + country, connection));
        register(registry, "search.databases.countries.JP", connection("search_jp_late")); // does not exist yet
    }

    @Test
    void anEventFromTheRoomServiceBecomesAListing() {
        UUID room = UUID.randomUUID();

        publish(event(room, 1));

        awaitListing("VN", room);
        assertThat(router.forCountry("VN").queryForMap("""
                SELECT city_code, room_name, room_type, amenities::text, images::text, price_amount, currency, quantity,
                    capacity, bookable, available_from::text, available_until, description, branch_address
                FROM search_listing WHERE room_id = ?""", room))
                .containsEntry("city_code", "hcmc").containsEntry("room_name", "Deluxe Double")
                .containsEntry("room_type", "DOUBLE_BED").containsEntry("amenities", "{FREE_WIFI,KITCHEN}")
                .containsEntry("images", "{https://img/cover.jpg,https://img/second.jpg}")
                .containsEntry("price_amount", 1_200_000L).containsEntry("currency", "VND")
                .containsEntry("quantity", 4).containsEntry("capacity", 2).containsEntry("bookable", true)
                .containsEntry("available_from", "2027-01-01").containsEntry("available_until", null)
                .containsEntry("description", "River view").containsEntry("branch_address", "1 Nguyen Hue");
    }

    @Test
    void anIncompleteEventIsDroppedAndOneThatCannotBeStoredIsSetAside() {
        Map<String, Object> incomplete = event(UUID.randomUUID(), 1); // like the rooms published by hand for Booking
        List.of("countryCode", "cityCode", "roomType", "description", "amenities").forEach(incomplete::remove);
        Map<String, Object> unknownCountry = event(UUID.randomUUID(), 1);
        unknownCountry.put("countryCode", "FR");
        Map<String, Object> unknownType = event(UUID.randomUUID(), 1);
        unknownType.put("roomType", "CASTLE");
        UUID good = UUID.randomUUID();

        publish(incomplete, unknownCountry, unknownType, event(good, 1));

        awaitListing("VN", good);
        assertThat(databases.directory().queryForList("SELECT record_key FROM room_event_failure ORDER BY kafka_offset",
                String.class)).containsExactly(key(unknownCountry), key(unknownType));
    }

    @Test
    void anEventWaitsForItsDatabaseAndIsNotLost() throws InterruptedException {
        UUID room = UUID.randomUUID();
        Map<String, Object> event = event(room, 1);
        event.put("countryCode", "JP");

        publish(event);
        Thread.sleep(1500); // several tries fail
        assertThat(databases.directory().queryForList("SELECT room_id FROM room_route")).isEmpty();
        createDatabase("search_jp_late");
        databases.startMissing();

        awaitListing("JP", room);
        assertThat(databases.directory().queryForList("SELECT 1 FROM room_event_failure")).isEmpty();
    }

    private void awaitListing(String country, UUID room) {
        await().atMost(Duration.ofSeconds(30)).ignoreException(SearchDatabaseUnavailableException.class)
                .untilAsserted(() -> assertThat(router.forCountry(country).queryForList(
                        "SELECT 1 FROM search_listing WHERE room_id = ?", room)).hasSize(1));
    }

    // Same field names as RoomUpserted in the Room Service (M2-04), with the fields Search does not read.
    private static Map<String, Object> event(UUID room, long sourceVersion) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("roomId", room);
        payload.put("branchId", UUID.randomUUID());
        payload.put("providerId", UUID.randomUUID());
        payload.put("countryCode", "VN");
        payload.put("cityCode", "hcmc");
        payload.put("branchAddress", "1 Nguyen Hue");
        payload.put("timezone", "Asia/Ho_Chi_Minh");
        payload.put("name", "Deluxe Double");
        payload.put("description", "River view");
        payload.put("roomType", "DOUBLE_BED");
        payload.put("capacity", 2);
        payload.put("quantity", 4);
        payload.put("pricePerNight", Map.of("amount", 1_200_000, "currency", "VND"));
        payload.put("availableFrom", "2027-01-01");
        payload.put("availableUntil", null);
        payload.put("bookable", true);
        payload.put("status", "ACTIVE");
        payload.put("amenities", List.of("FREE_WIFI", "KITCHEN"));
        payload.put("images", List.of(
                Map.of("url", "https://img/second.jpg", "thumbUrl", "https://img/second-s.jpg", "sortOrder", 1),
                Map.of("url", "https://img/cover.jpg", "thumbUrl", "https://img/cover-s.jpg", "sortOrder", 0)));
        payload.put("sourceVersion", sourceVersion);
        payload.put("updatedAt", "2026-12-26T09:00:00Z");
        return payload;
    }

    private static String key(Map<String, Object> event) {
        return event.get("roomId").toString();
    }

    @SafeVarargs
    private void publish(Map<String, Object>... events) {
        Properties config = new Properties();
        config.put("bootstrap.servers", KAFKA.getBootstrapServers());
        try (var producer = new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            for (Map<String, Object> event : events) {
                producer.send(new ProducerRecord<>("pp.room.events", key(event), codec.encode(
                        MessageEnvelope.event("room.upserted", UUID.randomUUID().toString(), event))));
            }
        } // close() sends what is waiting
    }
}
