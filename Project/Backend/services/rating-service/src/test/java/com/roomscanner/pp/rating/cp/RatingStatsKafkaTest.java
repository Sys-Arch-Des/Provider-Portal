package com.roomscanner.pp.rating.cp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.Topics;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.AbstractMessageListenerContainer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * M2-38a and M2-38b over a real Kafka 4.1.1 (the Machine 4 version): the Rating Service asks with its real
 * {@link RatingStatsClient} and {@link ReviewListClient}, and a test responder plays CP on {@code rs.cp.rating.request} / {@code rs.cp.rating.response}.
 * The Team 14 password is not needed. One resend of 1 s here keeps the no-reply case short; D1's real values
 * (three resends, 5 s) are pp-messaging's defaults and covered by its own tests.
 */
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "pp.messaging.retry.max-resends=1",
        "pp.messaging.retry.reply-timeout=1s",
        // M2-64 review: the refresh really runs here, every second.
        "rating.refresh.tick=1s", "rating.refresh.initial-delay=1s"
})
@Testcontainers
class RatingStatsKafkaTest {

    private static final String REQUEST_TOPIC = KafkaOperations.CP_02_RATING_STATS.requestTopic();
    private static final String RESPONSE_TOPIC = KafkaOperations.CP_02_RATING_STATS.replyTopic();

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.1");

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    private static FakeCp cp;

    /** The library never creates topics (the Machine 4 operator does), so the test creates them first. */
    @BeforeAll
    static void startFakeCp() throws Exception {
        try (Admin admin = Admin.create(Map.<String, Object>of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(REQUEST_TOPIC, 1, (short) 1),
                    new NewTopic(RESPONSE_TOPIC, 1, (short) 1),
                    new NewTopic(Topics.RATING_EVENTS, 1, (short) 1),
                    new NewTopic(Topics.ROOM_EVENTS, 1, (short) 1))).all().get();
        }
        cp = new FakeCp(kafka.getBootstrapServers());
    }

    @AfterAll
    static void stopFakeCp() throws Exception {
        if (cp != null) {
            cp.close();
        }
    }

    @Autowired
    RatingStatsClient client;

    @Autowired
    ReviewListClient reviews;

    /** What the summary API uses: the M2-38c cache in front of RatingStatsClient. */
    @Autowired
    RatingStatsSource cachedRatings;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    /** RoomEventErrorHandling's bean: retries a room event while the Rating DB is down. */
    @Autowired
    DefaultErrorHandler roomEventErrorHandler;

    private final UUID provider = UUID.randomUUID();

    @Test
    void cpAnswersAndTheStatisticsComeBackUnchanged() throws Exception {
        cp.answer = request -> RatingStatsClientTest.statistics(provider);
        UUID correlationId = UUID.randomUUID();

        RatingStatsResult result = client.fetch(provider, correlationId).get(20, TimeUnit.SECONDS);

        assertThat(result).isInstanceOfSatisfying(RatingStatsResult.Found.class, found -> {
            assertThat(found.correlationId()).isEqualTo(correlationId.toString());
            assertThat(found.statistics().overall().average()).isEqualByComparingTo("4.6");
            assertThat(found.statistics().subcategory(RatingMetric.ROOM).orElseThrow().average()).isNull();
            assertThat(found.statistics().subcategory(RatingMetric.SERVICE).orElseThrow()
                    .presetOptions().get(0).percentage()).isEqualByComparingTo("33.3");
        });

        ConsumerRecord<String, String> request = cp.requestsFor(correlationId.toString(), 1).get(0);
        MessageEnvelope<JsonNode> envelope = cp.codec.decode(request.value());
        assertThat(request.key()).isEqualTo(provider.toString());
        assertThat(envelope.type()).isEqualTo("rating.stats.request");
        assertThat(envelope.payload().get("platformId").asText()).isEqualTo("platform-14");
        assertThat(envelope.payload().get("providerId").asText()).isEqualTo(provider.toString());
        assertThat(envelope.payload().get("metrics").size()).isEqualTo(4);
    }

    @Test
    void silenceFromCpEndsAsTemporarilyUnavailableAfterTheResend() throws Exception {
        cp.answer = request -> null;
        UUID correlationId = UUID.randomUUID();

        RatingStatsResult result = client.fetch(provider, correlationId).get(20, TimeUnit.SECONDS);

        assertThat(result).isInstanceOf(RatingStatsResult.Unavailable.class);
        List<ConsumerRecord<String, String>> attempts = cp.requestsFor(correlationId.toString(), 2);
        assertThat(attempts).extracting(ConsumerRecord::key).containsOnly(provider.toString());
        assertThat(attempts).extracting(attempt -> cp.codec.decode(attempt.value()).attempt()).containsExactly(1, 2);
    }

    @Test
    void cpAnswersAReviewPageAndTheCursorComesBackUnchanged() throws Exception {
        cp.answer = request -> """
                {"items": [{"reviewId": "rev-1", "customerName": "Guest A", "overall": 5,
                            "comment": "Easy check-in.", "createdAt": "2026-11-18T09:00:00Z"}],
                 "nextCursor": "page-3"}
                """;
        UUID correlationId = UUID.randomUUID();

        ReviewListResult result = reviews.fetch(provider, "page-2", 10, correlationId).get(20, TimeUnit.SECONDS);

        assertThat(result).isInstanceOfSatisfying(ReviewListResult.Found.class, found -> {
            assertThat(found.correlationId()).isEqualTo(correlationId.toString());
            assertThat(found.page().items()).extracting(ReviewPage.Review::reviewId).containsExactly("rev-1");
            assertThat(found.page().nextCursor()).isEqualTo("page-3");
        });
        ConsumerRecord<String, String> request = cp.requestsFor(correlationId.toString(), 1).get(0);
        MessageEnvelope<JsonNode> envelope = cp.codec.decode(request.value());
        assertThat(request.key()).isEqualTo(provider.toString());
        assertThat(envelope.type()).isEqualTo("review.list.request");
        assertThat(envelope.payload().get("platformId").asText()).isEqualTo("platform-14");
        assertThat(envelope.payload().get("providerId").asText()).isEqualTo(provider.toString());
        assertThat(envelope.payload().get("cursor").asText()).isEqualTo("page-2");
        assertThat(envelope.payload().get("limit").asInt()).isEqualTo(10);
    }

    @Test
    void silenceFromCpOnAReviewPageEndsAsTemporarilyUnavailableAfterTheResend() throws Exception {
        cp.answer = request -> null;
        UUID correlationId = UUID.randomUUID();

        ReviewListResult result = reviews.fetch(provider, null, 10, correlationId).get(20, TimeUnit.SECONDS);

        assertThat(result).isInstanceOf(ReviewListResult.Unavailable.class);
        assertThat(cp.requestsFor(correlationId.toString(), 2))
                .extracting(attempt -> cp.codec.decode(attempt.value()).attempt()).containsExactly(1, 2);
    }

    @Test
    void aCachedAnswerSendsNothingOverKafka() throws Exception {
        cp.answer = request -> RatingStatsClientTest.statistics(provider);

        RatingStatsResult first = cachedRatings.fetch(provider).get(20, TimeUnit.SECONDS);
        awaitLogged(provider); // the cache is written just after the answer, before the log
        RatingStatsResult second = cachedRatings.fetch(provider).get(20, TimeUnit.SECONDS);

        assertThat(first).isInstanceOf(RatingStatsResult.Found.class);
        assertThat(first.attempts()).isOne();
        cp.requestsFor(first.correlationId(), 1);
        assertThat(second).isInstanceOfSatisfying(RatingStatsResult.Found.class, found -> {
            assertThat(found.attempts()).isZero();
            assertThat(found.statistics()).isEqualTo(((RatingStatsResult.Found) first).statistics());
        });
        Thread.sleep(1_000); // anything sent for the second call would have reached CP by now
        assertThat(cp.received).noneMatch(record -> provider.toString().equals(record.key()));
    }

    @Test
    void aReviewPageWithoutAReviewIdOverKafkaIsTemporarilyUnavailable() throws Exception {
        // #194 review: a malformed CP-03 reply through the real broker, not only through the test responder.
        cp.answer = request -> """
                {"items": [{"customerName": "Guest A", "overall": 5, "createdAt": "2026-11-18T09:00:00Z"}],
                 "nextCursor": null}
                """;
        UUID correlationId = UUID.randomUUID();

        ReviewListResult result = reviews.fetch(provider, null, 10, correlationId).get(20, TimeUnit.SECONDS);

        assertThat(result).isInstanceOfSatisfying(ReviewListResult.Unavailable.class, unavailable -> {
            assertThat(unavailable.code().name()).isEqualTo("TEMPORARILY_UNAVAILABLE");
            assertThat(unavailable.reason()).contains("reviewId");
        });
        cp.requestsFor(correlationId.toString(), 1);
        // The reply arrived, so pp-messaging must not resend: wait past the 1 s reply timeout and look again.
        cp.assertNoMoreRequestsFor(correlationId.toString(), Duration.ofMillis(2_500));
    }

    @Test
    void aNewAnswerReachesSearchOnPpRatingEvents() throws Exception {
        // M2-64 end to end: CP answers, the cache keeps it, the outbox relay publishes it for Search.
        cp.answer = request -> RatingStatsClientTest.statistics(provider);

        assertThat(cachedRatings.fetch(provider).get(20, TimeUnit.SECONDS)).isInstanceOf(RatingStatsResult.Found.class);

        ConsumerRecord<String, String> event = ratingEventFor(provider);
        MessageEnvelope<JsonNode> envelope = cp.codec.decode(event.value());
        assertThat(envelope.type()).isEqualTo("provider.rating.updated");
        assertThat(envelope.payload().get("providerId").asText()).isEqualTo(provider.toString());
        assertThat(envelope.payload().get("overallRating").decimalValue()).isEqualByComparingTo("4.6");
        assertThat(envelope.payload().get("ratingCount").asInt()).isEqualTo(10);
        assertThat(envelope.payload().hasNonNull("refreshedAt")).isTrue();
    }

    @Test
    void aRoomEventAddsItsProviderToTheHourlyRefresh() throws Exception {
        // M2-64 review: the provider of every room is refreshed, also if it never opens its Reviews page.
        cp.answer = request -> RatingStatsClientTest.statistics(provider);
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(Map.<String, Object>of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()),
                new StringSerializer(), new StringSerializer())) {
            UUID room = UUID.randomUUID();
            producer.send(new ProducerRecord<>(Topics.ROOM_EVENTS, room.toString(), cp.codec.encode(MessageEnvelope.event(
                    "room.upserted", Map.of("roomId", room, "providerId", provider, "status", "ACTIVE",
                            "sourceVersion", 1))))).get(10, TimeUnit.SECONDS);
        }

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (ratedProviders() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertThat(ratedProviders()).isOne();
        // The schedule asked CP and published the answer, without any page load.
        assertThat(ratingEventFor(provider)).isNotNull();
    }

    @Test
    void theRoomListenerReadsFromTheStartAndKeepsTryingATopicItMayNotReadYet() {
        var settings = listeners.getListenerContainer("rating-room-events").getContainerProperties();

        assertThat(settings.getKafkaConsumerProperties().getProperty("auto.offset.reset")).isEqualTo("earliest");
        assertThat(settings.getAuthExceptionRetryInterval()).isEqualTo(Duration.ofSeconds(10));
    }

    /** Without it Spring's default handler would skip a room event after a few quick tries while the DB is down. */
    @Test
    void theRoomListenerUsesTheErrorHandlerThatRetriesWhileTheDatabaseIsDown() {
        var container = (AbstractMessageListenerContainer<?, ?>) listeners.getListenerContainer("rating-room-events");

        assertThat(container.getCommonErrorHandler()).isSameAs(roomEventErrorHandler);
    }

    private int ratedProviders() {
        return jdbc.queryForObject("SELECT count(*) FROM rated_provider WHERE provider_id = ?", Integer.class, provider);
    }

    /** Reads pp.rating.events from the start until the provider's event comes. */
    private static ConsumerRecord<String, String> ratingEventFor(UUID provider) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "test-search-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(properties, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.RATING_EVENTS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (provider.toString().equals(record.key())) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("No event for " + provider + " on " + Topics.RATING_EVENTS);
    }

    /** Waits until the provider's request is logged with its outcome: the cache is written before the log. */
    private void awaitLogged(UUID provider) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (logged(provider) == 0 && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(logged(provider)).as("request logged with its outcome").isOne();
    }

    private int logged(UUID provider) {
        return jdbc.queryForObject("SELECT count(*) FROM rating_request WHERE provider_id = ? AND status <> 'PENDING'",
                Integer.class, provider);
    }

    /** Plays CP: reads every CP-02 and CP-03 request and, if {@link #answer} gives data, replies with it. */
    private static final class FakeCp implements AutoCloseable {

        final EnvelopeCodec codec = new EnvelopeCodec();
        final LinkedBlockingQueue<ConsumerRecord<String, String>> received = new LinkedBlockingQueue<>();
        volatile Function<MessageEnvelope<JsonNode>, String> answer = request -> null;

        private final KafkaConsumer<String, String> consumer;
        private final KafkaProducer<String, String> producer;
        private final Thread loop;

        FakeCp(String bootstrapServers) {
            Properties consumerProperties = new Properties();
            consumerProperties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
            consumerProperties.put(ConsumerConfig.GROUP_ID_CONFIG, "test-fake-cp-" + UUID.randomUUID());
            consumerProperties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            consumer = new KafkaConsumer<>(consumerProperties, new StringDeserializer(), new StringDeserializer());
            Properties producerProperties = new Properties();
            producerProperties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
            producer = new KafkaProducer<>(producerProperties, new StringSerializer(), new StringSerializer());
            consumer.subscribe(List.of(REQUEST_TOPIC));
            loop = new Thread(this::run, "fake-cp");
            loop.setDaemon(true);
            loop.start();
        }

        private void run() {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                        received.add(record);
                        MessageEnvelope<JsonNode> request = codec.decode(record.value());
                        String data = answer.apply(request);
                        if (data != null) {
                            String replyType = request.type().equals(KafkaOperations.CP_03_REVIEW_LIST.requestType())
                                    ? KafkaOperations.CP_03_REVIEW_LIST.replyType()
                                    : KafkaOperations.CP_02_RATING_STATS.replyType();
                            producer.send(new ProducerRecord<>(RESPONSE_TOPIC, record.key(), codec.encode(
                                    request.reply(replyType, Reply.ok(parse(data))))));
                            producer.flush();
                        }
                    }
                }
            } catch (WakeupException e) {
                // closing
            } finally {
                consumer.close();
            }
        }

        /** Waits for the given number of attempts of one logical request. */
        List<ConsumerRecord<String, String>> requestsFor(String correlationId, int count) throws InterruptedException {
            List<ConsumerRecord<String, String>> matching = new ArrayList<>();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (matching.size() < count && System.nanoTime() < deadline) {
                ConsumerRecord<String, String> next = received.poll(200, TimeUnit.MILLISECONDS);
                if (next != null && codec.decode(next.value()).correlationId().equals(correlationId)) {
                    matching.add(next);
                }
            }
            assertThat(matching).as("attempts of %s seen by CP", correlationId).hasSize(count);
            return matching;
        }

        /** Fails if another attempt of this request reaches CP within the window. */
        void assertNoMoreRequestsFor(String correlationId, Duration window) throws InterruptedException {
            long deadline = System.nanoTime() + window.toNanos();
            while (System.nanoTime() < deadline) {
                ConsumerRecord<String, String> next = received.poll(100, TimeUnit.MILLISECONDS);
                if (next != null) {
                    assertThat(codec.decode(next.value()).correlationId())
                            .as("a resend of %s after its reply", correlationId).isNotEqualTo(correlationId);
                }
            }
        }

        private static JsonNode parse(String json) {
            try {
                return EnvelopeCodec.defaultMapper().readTree(json);
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
        }

        @Override
        public void close() throws InterruptedException {
            consumer.wakeup();
            loop.join(5_000);
            producer.close(Duration.ofSeconds(5));
        }
    }
}
