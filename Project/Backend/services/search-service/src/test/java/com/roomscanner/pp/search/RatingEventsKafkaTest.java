package com.roomscanner.pp.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.search.shard.SearchDatabases;
import com.roomscanner.pp.search.shard.SearchShardRouter;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Arrays;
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
 * M2-64 with the whole service and a real Kafka: rating events in the Rating Service's shape go in on
 * pp.rating.events and come out in search_provider_rating of every country.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "search.room-events.retry.initial=100ms",
        "search.room-events.retry.max=500ms", "search.databases.retry-interval=1h"})
class RatingEventsKafkaTest extends SearchDatabasesTestSupport {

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

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        register(registry, "search.databases.directory", properties().directory());
        properties().countries().forEach((country, connection) ->
                register(registry, "search.databases.countries." + country, connection));
    }

    @Test
    void aRatingFromTheRatingServiceReachesEveryCountry() {
        UUID provider = UUID.randomUUID();

        publish(event(provider, "4.64", 10, "2026-12-29T09:00:00Z"));

        awaitRating("VN", provider, new BigDecimal("4.64"), 10);
        awaitRating("US", provider, new BigDecimal("4.64"), 10);
    }

    @Test
    void aRepeatedOrOlderEventChangesNothing() {
        UUID provider = UUID.randomUUID();
        UUID marker = UUID.randomUUID();
        Map<String, Object> first = event(provider, "4.6", 10, "2026-12-29T09:00:00Z");

        // Kafka can deliver an event twice (at least once), and a late instance can publish an older answer.
        publish(first, first, event(provider, "2.0", 1, "2026-12-29T08:00:00Z"));
        // Same key, so the same partition: once the marker is stored, the events before it were handled.
        send(provider.toString(), codec.encode(MessageEnvelope.event("provider.rating.updated",
                UUID.randomUUID().toString(), event(marker, "1.0", 1, "2026-12-29T09:00:00Z"))));

        awaitRating("VN", marker, new BigDecimal("1.00"), 1);
        assertThat(rating("US", provider)).containsExactly(new BigDecimal("4.60"), 10);
        assertThat(rating("VN", provider)).containsExactly(new BigDecimal("4.60"), 10);
    }

    @Test
    void aProviderWithoutReviewsIsStoredAsNotRatedAndBadMessagesAreDropped() {
        UUID provider = UUID.randomUUID();
        Map<String, Object> tooHigh = event(UUID.randomUUID(), "7.0", 3, "2026-12-29T09:00:00Z");
        Map<String, Object> noCount = event(UUID.randomUUID(), "4.0", 3, "2026-12-29T09:00:00Z");
        noCount.remove("ratingCount");

        send(UUID.randomUUID().toString(), "not an envelope");
        publish(tooHigh, noCount, event(provider, null, 0, "2026-12-29T09:00:00Z"));

        awaitRating("VN", provider, null, 0);
        assertThat(router.forCountry("VN").queryForList("SELECT provider_id FROM search_provider_rating", UUID.class))
                .containsExactly(provider);
        assertThat(databases.directory().queryForList("SELECT 1 FROM room_event_failure")).isEmpty();
    }

    @Test
    void aRatingWaitsForADatabaseThatCannotBeWrittenAndIsNotLost() throws InterruptedException {
        UUID provider = UUID.randomUUID();
        changeUnitedStates("SET default_transaction_read_only = on"); // as during a failover
        try {
            publish(event(provider, "4.6", 10, "2026-12-29T09:00:00Z"));
            Thread.sleep(3000); // several tries fail
            assertThat(rating("US", provider)).isEmpty();
            assertThat(databases.directory().queryForList("SELECT 1 FROM room_event_failure")).isEmpty();
        } finally {
            changeUnitedStates("RESET default_transaction_read_only");
        }

        awaitRating("US", provider, new BigDecimal("4.60"), 10);
        awaitRating("VN", provider, new BigDecimal("4.60"), 10);
    }

    @Test
    void onlyProviderRatingUpdatedIsStored() {
        UUID other = UUID.randomUUID();
        UUID provider = UUID.randomUUID();
        send(other.toString(), codec.encode(MessageEnvelope.event("provider.rating.deleted", UUID.randomUUID().toString(),
                event(other, "4.0", 3, "2026-12-29T09:00:00Z"))));
        // Same key, so the same partition: once this one is stored, the one before it was handled.
        send(other.toString(), codec.encode(MessageEnvelope.event("provider.rating.updated", UUID.randomUUID().toString(),
                event(provider, "4.6", 10, "2026-12-29T09:00:00Z"))));

        awaitRating("VN", provider, new BigDecimal("4.60"), 10);
        assertThat(rating("VN", other)).isEmpty();
    }

    /**
     * M2-64 review: a new Search group reads the ratings published before it started (earliest offset), and a topic
     * it may not read yet (a Machine 4 grant missing) is tried again every 10 s instead of stopping the listener.
     */
    @Test
    void theListenerReadsFromTheStartAndKeepsTryingATopicItMayNotReadYet() {
        MessageListenerContainer container = listeners.getListenerContainer("search-rating-events");

        assertThat(container.getContainerProperties().getKafkaConsumerProperties().getProperty("auto.offset.reset"))
                .isEqualTo("earliest");
        assertThat(container.getContainerProperties().getAuthExceptionRetryInterval()).isEqualTo(Duration.ofSeconds(10));
    }

    /** Open connections are closed, because they would keep the old setting. */
    private static void changeUnitedStates(String setting) {
        asAdmin("ALTER DATABASE search_us " + setting);
        asAdmin("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = 'search_us'");
    }

    private void awaitRating(String country, UUID provider, BigDecimal average, int count) {
        await().atMost(Duration.ofSeconds(30)).ignoreExceptionsInstanceOf(DataAccessException.class)
                .untilAsserted(() -> assertThat(rating(country, provider)).containsExactly(average, count));
    }

    private List<Object> rating(String country, UUID provider) {
        return router.forCountry(country).query(
                "SELECT overall_rating, rating_count FROM search_provider_rating WHERE provider_id = ?",
                (row, index) -> Arrays.asList(row.getBigDecimal(1), (Object) row.getInt(2)), provider)
                .stream().findFirst().orElse(List.of());
    }

    // Same field names as ProviderRatingUpdated in the Rating Service (M2-64).
    private static Map<String, Object> event(UUID provider, String rating, int count, String refreshedAt) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("providerId", provider);
        payload.put("overallRating", rating == null ? null : new BigDecimal(rating));
        payload.put("ratingCount", count);
        payload.put("refreshedAt", refreshedAt);
        return payload;
    }

    @SafeVarargs
    private void publish(Map<String, Object>... events) {
        for (Map<String, Object> event : events) {
            send(event.get("providerId").toString(), codec.encode(
                    MessageEnvelope.event("provider.rating.updated", UUID.randomUUID().toString(), event)));
        }
    }

    private static void send(String key, String json) {
        Properties config = new Properties();
        config.put("bootstrap.servers", KAFKA.getBootstrapServers());
        try (var producer = new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(new ProducerRecord<>("pp.rating.events", key, json));
        } // close() sends what is waiting
    }
}
