package com.roomscanner.pp.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/**
 * M2-67 with the whole service and a real Kafka: profile events in the Account Service's shape on pp.profile.events and
 * room events in the Room Service's shape on pp.room.events meet in the listing, whichever comes first.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "search.room-events.retry.initial=100ms",
        "search.room-events.retry.max=500ms", "search.databases.retry-interval=1h"})
class ProfileEventsKafkaTest extends SearchDatabasesTestSupport {

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    static {
        KAFKA.start();
    }

    @Autowired
    private SearchDatabases databases;

    @Autowired
    private SearchShardRouter router;

    @Autowired
    private KafkaListenerEndpointRegistry listeners;

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final UUID provider = UUID.randomUUID();

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        register(registry, "search.databases.directory", properties().directory());
        properties().countries().forEach((country, connection) ->
                register(registry, "search.databases.countries." + country, connection));
    }

    @Test
    void theRoomComesFirstThenTheProfile() {
        UUID room = publishRoom();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(listing(room)).hasSize(1));
        assertThat(listing(room).getFirst()).containsEntry("provider_name", null);

        publishProfile(profile("Lotus", 1));

        awaitName(room, "Lotus");
    }

    @Test
    void theProfileComesFirstThenTheRoom() {
        publishProfile(profile("Lotus", 1));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(router.forCountry("VN").queryForList(
                "SELECT name FROM search_provider_profile WHERE provider_id = ?", String.class, provider))
                .containsExactly("Lotus"));

        awaitName(publishRoom(), "Lotus");
    }

    /** Both at once, many times: whatever the order inside Search, no room may stay without its name. */
    @Test
    void roomsAndProfilesThatArriveTogetherAlwaysMeet() {
        Map<UUID, UUID> rooms = new HashMap<>();
        for (int i = 0; i < 50; i++) {
            UUID each = UUID.randomUUID();
            Map<String, Object> profile = profile("Name " + each, 1);
            profile.put("providerId", each);
            rooms.put(publishRoom(each), each);
            publishProfile(profile);
        }

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> rooms.forEach((room, each) ->
                assertThat(listing(room)).singleElement().satisfies(row ->
                        assertThat(row).containsEntry("provider_name", "Name " + each))));
    }

    @Test
    void aBadMessageOrAnotherTypeIsDroppedAndTheNextOneGoesOn() {
        UUID room = publishRoom();
        Map<String, Object> noVersion = profile("No version", 9);
        noVersion.remove("version");

        send("pp.profile.events", provider.toString(), "not an envelope");
        send("pp.profile.events", provider.toString(), codec.encode(MessageEnvelope.event("provider.profile.deleted", profile("Other type", 9))));
        publishProfile(noVersion);
        publishProfile(profile("Lotus", 1));

        awaitName(room, "Lotus");
        assertThat(databases.directory().queryForList("SELECT 1 FROM room_event_failure")).isEmpty();
    }

    @Test
    void anEventSearchCannotStoreIsSetAsideAndTheNextOneGoesOn() {
        UUID room = publishRoom();
        Map<String, Object> unknownCategory = profile("Castle", 1);
        unknownCategory.put("category", "CASTLE");

        publishProfile(unknownCategory);
        publishProfile(profile("Lotus", 2));

        awaitName(room, "Lotus");
        assertThat(databases.directory().queryForList("SELECT topic, record_key FROM room_event_failure"))
                .containsExactly(Map.of("topic", "pp.profile.events", "record_key", provider.toString()));
    }

    @Test
    void aProfileWaitsForADatabaseThatCannotBeWrittenAndIsNotLost() throws InterruptedException {
        changeUnitedStates("SET default_transaction_read_only = on"); // as during a failover
        try {
            publishProfile(profile("Lotus", 1));
            Thread.sleep(3000); // several tries fail
            assertThat(databases.directory().queryForList("SELECT 1 FROM room_event_failure")).isEmpty();
        } finally {
            changeUnitedStates("RESET default_transaction_read_only");
        }

        await().atMost(Duration.ofSeconds(30)).ignoreExceptionsInstanceOf(DataAccessException.class)
                .untilAsserted(() -> assertThat(router.forCountry("US").queryForList(
                        "SELECT name FROM search_provider_profile WHERE provider_id = ?", String.class, provider))
                        .containsExactly("Lotus"));
    }

    /** As for ratings (M2-64): from the start of the topic, and a topic that is not granted yet is tried again. */
    @Test
    void theListenerReadsFromTheStartAndKeepsTryingATopicItMayNotReadYet() {
        MessageListenerContainer container = listeners.getListenerContainer("search-profile-events");

        assertThat(container.getGroupId()).isEqualTo("rs.pp.search.profile-events");
        assertThat(container.getContainerProperties().getKafkaConsumerProperties().getProperty("auto.offset.reset"))
                .isEqualTo("earliest");
        assertThat(container.getContainerProperties().getAuthExceptionRetryInterval()).isEqualTo(Duration.ofSeconds(10));
    }

    /** Open connections are closed, because they would keep the old setting. */
    private static void changeUnitedStates(String setting) {
        asAdmin("ALTER DATABASE search_us " + setting);
        asAdmin("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = 'search_us'");
    }

    private void awaitName(UUID room, String name) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(listing(room)).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("provider_name", name)
                        .containsEntry("provider_category", "HOTEL")
                        .containsEntry("logo_url", "https://portal.example.test/logo.webp")));
    }

    private List<Map<String, Object>> listing(UUID room) {
        return router.forCountry("VN").queryForList(
                "SELECT provider_name, provider_category, logo_url FROM search_listing WHERE room_id = ?", room);
    }

    // Same field names as ProviderProfileUpdated in the Account Service (M2-67).
    private Map<String, Object> profile(String name, long version) {
        return new HashMap<>(Map.of("providerId", provider, "name", name, "category", "HOTEL",
                "logoUrl", "https://portal.example.test/logo.webp", "version", version));
    }

    private void publishProfile(Map<String, Object> profile) {
        send("pp.profile.events", profile.get("providerId").toString(),
                codec.encode(MessageEnvelope.event("provider.profile.updated", profile)));
    }

    private UUID publishRoom() {
        return publishRoom(provider);
    }

    // Same field names as RoomUpserted in the Room Service (M2-04).
    private UUID publishRoom(UUID owner) {
        UUID room = UUID.randomUUID();
        Map<String, Object> event = new HashMap<>(Map.of("roomId", room, "providerId", owner,
                "branchId", UUID.randomUUID(), "countryCode", "VN", "cityCode", "hcmc", "name", "Deluxe",
                "description", "Quiet", "roomType", "DOUBLE_BED", "amenities", List.of("FREE_WIFI"),
                "images", List.of()));
        event.putAll(Map.of("capacity", 2, "quantity", 4, "pricePerNight", Map.of("amount", 1_200_000, "currency", "VND"),
                "bookable", true, "status", "ACTIVE", "sourceVersion", 1));
        send("pp.room.events", room.toString(), codec.encode(MessageEnvelope.event("room.upserted", event)));
        return room;
    }

    private static final KafkaProducer<String, String> PRODUCER = producer();

    private static KafkaProducer<String, String> producer() {
        Properties config = new Properties();
        config.put("bootstrap.servers", KAFKA.getBootstrapServers());
        return new KafkaProducer<>(config, new StringSerializer(), new StringSerializer());
    }

    private static void send(String topic, String key, String json) {
        PRODUCER.send(new ProducerRecord<>(topic, key, json));
        PRODUCER.flush();
    }
}
