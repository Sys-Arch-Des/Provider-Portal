package com.roomscanner.pp.rating.refresh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.ReplyError;
import com.roomscanner.pp.rating.cp.RatingStatistics;
import com.roomscanner.pp.rating.cp.RatingStatistics.Metric;
import com.roomscanner.pp.rating.cp.RatingStatsClient;
import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.ReviewListClient;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-64 review on a real PostgreSQL with a fake clock and a fake CP: every provider with a room is asked once per
 * hour and its answer is published for Search, without the provider opening its Reviews page. The schedule itself is
 * held (1 h) and each turn is run by the test. Kafka for room events is in RatingStatsKafkaTest.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "pp.messaging.reply-topics=",
        "pp.messaging.outbox.poll-interval=1h", "rating.room-events.enabled=false",
        "rating.refresh.initial-delay=1h", "rating.refresh.interval=1h", "rating.cache.ttl=10m"})
@Testcontainers
class RatingRefreshTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @MockitoBean
    RatingStatsClient cp;

    @MockitoBean
    ReviewListClient cpReviews;

    @Autowired
    RoomEventListener roomEvents;

    @Autowired
    RatingRefresh refresh;

    @Autowired
    MovableClock clock;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper json;

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final UUID provider = UUID.randomUUID();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM rated_provider");
        jdbc.update("DELETE FROM provider_rating_cache");
        jdbc.update("DELETE FROM rating_request");
        jdbc.update("DELETE FROM outbox_event");
        clock.now = Instant.parse("2026-12-29T09:00:00Z");
    }

    @Test
    void aProviderWithARoomGetsARatingForSearchWithoutOpeningItsReviewsPage() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(4.6, 10), 1));

        roomEvents.onMessage(roomEvent(provider));
        refresh.refreshDue();

        verify(cp, times(1)).fetch(eq(provider), any(UUID.class));
        assertThat(awaitPublished(1)).singleElement().satisfies(event -> {
            assertThat(event.get("overallRating").decimalValue()).isEqualByComparingTo("4.6");
            assertThat(event.get("ratingCount").asInt()).isEqualTo(10);
        });
    }

    @Test
    void eachProviderIsAskedOncePerIntervalAndAgainAfterIt() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(4.6, 10), 1));
        roomEvents.onMessage(roomEvent(provider));
        roomEvents.onMessage(roomEvent(provider)); // another room of the same provider keeps its turn

        refresh.refreshDue();
        awaitPublished(1);
        clock.advance(Duration.ofMinutes(59));
        refresh.refreshDue(); // not due yet
        verify(cp, times(1)).fetch(eq(provider), any(UUID.class));

        clock.advance(Duration.ofMinutes(1));
        answer(new RatingStatsResult.Found("c-2", stats(4.7, 11), 1));
        refresh.refreshDue();

        verify(cp, times(2)).fetch(eq(provider), any(UUID.class));
        assertThat(awaitPublished(2)).extracting(event -> event.get("ratingCount").asInt()).containsExactly(10, 11);
    }

    @Test
    void noAnswerFromCpPublishesNothingAndTheProviderIsAskedAgainInFiveMinutes() throws Exception {
        answer(new RatingStatsResult.Unavailable("c-1", "CP did not reply after 4 attempts", 4));
        roomEvents.onMessage(roomEvent(provider));

        refresh.refreshDue();
        awaitLogged(1);

        assertThat(published()).isEmpty(); // Search keeps the last rating
        assertThat(jdbc.queryForObject("SELECT next_refresh_at FROM rated_provider WHERE provider_id = ?",
                Timestamp.class, provider).toInstant()).isEqualTo(Instant.parse("2026-12-29T09:05:00Z")); // 5 min, not 1 h

        clock.advance(Duration.ofMinutes(5));
        answer(new RatingStatsResult.Refused("c-2", new ReplyError("FORBIDDEN", "not on this platform", false), 1));
        refresh.refreshDue();
        verify(cp, times(2)).fetch(eq(provider), any(UUID.class));
        awaitLogged(2);
        assertThat(published()).isEmpty();
    }

    @Test
    void aProviderTakenForThisTurnIsNotTakenAgainByAnotherCopy() {
        roomEvents.onMessage(roomEvent(provider));

        RatedProviders providers = new RatedProviders(jdbc, clock);
        assertThat(providers.takeDue(50, Duration.ofHours(1))).containsExactly(provider);
        assertThat(providers.takeDue(50, Duration.ofHours(1))).isEmpty();
    }

    @Test
    void onlyRoomEventsWithAProviderAreKept() {
        roomEvents.onMessage(codec.encode(MessageEnvelope.event("room.deleted", Map.of("providerId", provider))));
        roomEvents.onMessage(codec.encode(MessageEnvelope.event("room.upserted", Map.of("roomId", UUID.randomUUID()))));
        roomEvents.onMessage(codec.encode(MessageEnvelope.event("room.upserted", Map.of("providerId", "not-a-uuid"))));
        roomEvents.onMessage("not an envelope");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM rated_provider", Integer.class)).isZero();
        refresh.refreshDue();
        verify(cp, never()).fetch(any(UUID.class), any(UUID.class));
    }

    // ---- Helpers ----

    private String roomEvent(UUID providerId) {
        return codec.encode(MessageEnvelope.event("room.upserted", Map.of(
                "roomId", UUID.randomUUID(), "providerId", providerId, "status", "ACTIVE", "sourceVersion", 1)));
    }

    private void answer(RatingStatsResult result) {
        when(cp.fetch(eq(provider), any(UUID.class))).thenReturn(CompletableFuture.completedFuture(result));
    }

    private static RatingStatistics stats(double average, int count) {
        return new RatingStatistics("p", new Metric(BigDecimal.valueOf(average), count), Map.of());
    }

    /** The cache and its event are written just after the answer, on the rating workers. */
    private List<JsonNode> awaitPublished(int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (published().size() < count && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(published()).hasSize(count);
        return published();
    }

    private void awaitLogged(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (logged() < count && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(logged()).isEqualTo(count);
    }

    private int logged() {
        return jdbc.queryForObject("SELECT count(*) FROM rating_request WHERE provider_id = ? AND status <> 'PENDING'",
                Integer.class, provider);
    }

    private List<JsonNode> published() throws Exception {
        List<JsonNode> events = new ArrayList<>();
        for (String envelope : jdbc.queryForList(
                "SELECT payload::text FROM outbox_event WHERE aggregate_id = ? ORDER BY seq", String.class,
                provider.toString())) {
            events.add(json.readTree(envelope).get("payload"));
        }
        return events;
    }

    /** A clock the test moves on. */
    static class MovableClock extends Clock {

        volatile Instant now = Instant.parse("2026-12-29T09:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @TestConfiguration
    static class Clocks {

        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }
    }
}
