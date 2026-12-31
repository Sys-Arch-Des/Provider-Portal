package com.roomscanner.pp.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/** The whole service with a real Kafka: room events in the Room Service's shape go in, and CP's searches are answered. */
@SpringBootTest(properties = {"eureka.client.enabled=false", "search.room-events.retry.initial=100ms",
        "search.room-events.retry.max=500ms", "search.databases.retry-interval=1h",
        "search.top-providers.enabled=true"})
class SearchKafkaTest extends SearchDatabasesTestSupport {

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
        Map<String, Object> emptyAmenity = event(UUID.randomUUID(), 1);
        emptyAmenity.put("amenities", Arrays.asList("KITCHEN", null));
        UUID good = UUID.randomUUID();

        publish(incomplete, emptyAmenity, unknownCountry, unknownType, event(good, 1));

        awaitListing("VN", good);
        assertThat(router.forCountry("VN").queryForList("SELECT room_id FROM search_listing", UUID.class))
                .containsExactly(good);
        assertThat(databases.directory().queryForList("SELECT record_key FROM room_event_failure ORDER BY kafka_offset",
                String.class)).containsExactly(key(unknownCountry), key(unknownType));
    }

    @Test
    void anEventThatMovesARoomToAnotherCountryIsSetAside() {
        UUID room = UUID.randomUUID();
        Map<String, Object> moved = event(room, 2);
        moved.put("countryCode", "US");

        publish(event(room, 1), moved);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(databases.directory()
                .queryForList("SELECT record_key FROM room_event_failure", String.class)).containsExactly(key(moved)));
        assertThat(router.forCountry("VN").queryForList("SELECT 1 FROM search_listing WHERE room_id = ?", room))
                .hasSize(1);
        assertThat(router.forCountry("US").queryForList("SELECT 1 FROM search_listing WHERE room_id = ?", room))
                .isEmpty();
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

    @ParameterizedTest // nobody can connect; or connecting works, but nothing can be written (as during a failover)
    @CsvSource({"ALLOW_CONNECTIONS false, ALLOW_CONNECTIONS true",
            "SET default_transaction_read_only = on, RESET default_transaction_read_only"})
    void anEventWaitsForADatabaseThatStopsWhileTheServiceRuns(String stop, String start) throws InterruptedException {
        UUID room = UUID.randomUUID();
        Map<String, Object> event = event(room, 1);
        event.put("countryCode", "US");
        changeUnitedStates(stop);
        try {
            publish(event);
            Thread.sleep(3000); // several tries fail
            assertThat(databases.directory().queryForList("SELECT 1 FROM room_event_failure")).isEmpty();
            assertThat(databases.directory().queryForList("SELECT 1 FROM room_route")).isEmpty();
        } finally {
            changeUnitedStates(start);
        }

        awaitListing("US", room);
        assertThat(databases.directory().queryForList("SELECT 1 FROM room_event_failure")).isEmpty();
    }

    @Test
    void aRoomFromAnEventIsFoundByCpsSearch() {
        UUID room = UUID.randomUUID();
        publish(event(room, 1));
        awaitListing("VN", room);
        router.forCountry("VN").update("UPDATE search_listing SET provider_name = 'Lotus', provider_category = 'HOTEL'");

        send("rs.pp.search.request", "VN:hcmc", codec.encode(MessageEnvelope.request("provider.search.request", "c-1",
                Map.of("country", "VN", "city", "hcmc", "checkIn", "2027-01-10", "checkOut", "2027-01-12",
                        "adults", 2, "children", 0, "rooms", 1, "q", "deluxe", "limit", 10))));
        send("rs.pp.rooms.request", room.toString(), codec.encode(MessageEnvelope.request("room.get.request", "c-2",
                Map.of("roomId", room, "checkIn", "2027-01-10", "checkOut", "2027-01-12"))));

        ConsumerRecord<String, String> page = reply("rs.pp.search.response");
        assertThat(page.key()).isEqualTo("VN:hcmc");
        assertThat(codec.decode(page.value()).type()).isEqualTo("provider.search.response");
        assertThat(codec.decode(page.value()).correlationId()).isEqualTo("c-1");
        assertThat(codec.decode(page.value()).payload().at("/data/items/0/name").textValue()).isEqualTo("Lotus");
        var detail = codec.decode(reply("rs.pp.rooms.response").value());
        assertThat(detail.correlationId()).isEqualTo("c-2");
        assertThat(detail.payload().at("/data/roomId").textValue()).isEqualTo(room.toString());
    }

    @Test
    void anEditedRoomReplacesItsListing() {
        UUID room = UUID.randomUUID();
        Map<String, Object> first = event(room, 1);
        Map<String, Object> edited = new HashMap<>(first);
        edited.putAll(Map.of("name", "Garden Twin", "quantity", 1, "amenities", List.of("PETS_ALLOWED"),
                "pricePerNight", Map.of("amount", 990_000, "currency", "VND"), "sourceVersion", 2L));

        publish(first, edited);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(router.forCountry("VN").queryForList("""
                        SELECT room_name, quantity, amenities::text, price_amount, source_version
                        FROM search_listing WHERE room_id = ?""", room))
                        .containsExactly(Map.of("room_name", "Garden Twin", "quantity", 1,
                                "amenities", "{PETS_ALLOWED}", "price_amount", 990_000L, "source_version", 2L)));
    }

    @Test
    void theEventServiceGetsTheTopProvidersOfACity() {
        UUID room = UUID.randomUUID();
        publish(event(room, 1));
        awaitListing("VN", room);
        router.forCountry("VN").update("UPDATE search_listing SET provider_name = 'Lotus', provider_category = 'HOTEL'");

        send("pp.search.top.request", "c-3", codec.encode(MessageEnvelope.request("provider.top.request", "c-3",
                Map.of("country", "VN", "city", "hcmc", "date", "2027-01-10"))));

        var answer = codec.decode(reply("pp.search.top.response").value());
        assertThat(answer.type()).isEqualTo("provider.top.response");
        assertThat(answer.correlationId()).isEqualTo("c-3");
        assertThat(answer.payload().at("/data/providers/0/name").textValue()).isEqualTo("Lotus");
    }

    /** Open connections are closed, because they would keep the old setting. */
    private static void changeUnitedStates(String setting) {
        asAdmin("ALTER DATABASE search_us " + setting);
        asAdmin("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = 'search_us'");
    }

    private void awaitListing(String country, UUID room) {
        await().atMost(Duration.ofSeconds(30)).ignoreException(SearchDatabaseUnavailableException.class)
                .ignoreExceptionsInstanceOf(DataAccessException.class)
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
        for (Map<String, Object> event : events) {
            send("pp.room.events", key(event),
                    codec.encode(MessageEnvelope.event("room.upserted", UUID.randomUUID().toString(), event)));
        }
    }

    private static void send(String topic, String key, String json) {
        Properties config = new Properties();
        config.put("bootstrap.servers", KAFKA.getBootstrapServers());
        try (var producer = new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(new ProducerRecord<>(topic, key, json));
        } // close() sends what is waiting
    }

    /** The first reply on a topic. */
    private static ConsumerRecord<String, String> reply(String topic) {
        Properties config = new Properties();
        config.put("bootstrap.servers", KAFKA.getBootstrapServers());
        config.put("group.id", "cp-test-" + topic);
        config.put("auto.offset.reset", "earliest");
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            for (int tries = 0; tries < 30; tries++) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(1))) {
                    return record;
                }
            }
        }
        throw new AssertionError("No reply on " + topic);
    }
}
