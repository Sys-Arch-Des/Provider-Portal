package com.roomscanner.pp.rating.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import com.roomscanner.pp.messaging.ReplyError;
import com.roomscanner.pp.rating.cp.RatingMetric;
import com.roomscanner.pp.rating.cp.RatingStatistics;
import com.roomscanner.pp.rating.cp.RatingStatistics.Metric;
import com.roomscanner.pp.rating.cp.RatingStatistics.PresetOption;
import com.roomscanner.pp.rating.cp.RatingStatistics.Subcategory;
import com.roomscanner.pp.rating.cp.RatingStatsClient;
import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.RatingStatsSource;
import com.roomscanner.pp.rating.cp.ReviewListClient;
import com.roomscanner.pp.rating.cp.ReviewListResult;
import com.roomscanner.pp.rating.cp.ReviewListSource;
import com.roomscanner.pp.rating.cp.ReviewPage;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-38c on a real PostgreSQL with a fake clock and a fake CP: a cached answer sends no request, an expired one asks
 * again and is replaced, failures are never cached, a slow older reply never replaces a newer one, cache and log
 * failures never reach the caller, and every request is logged in rating_request. The database being down is
 * RatingDatabaseDownTest (its own database, so its dead connections cannot reach these tests); CP over Kafka is
 * RatingStatsKafkaTest; D1 is RatingStatsD1Test.
 */
// No Kafka: the relay never runs (1 h), so the events Search would get stay in outbox_event for the tests to read.
@SpringBootTest(properties = {"eureka.client.enabled=false", "pp.messaging.reply-topics=", "rating.cache.ttl=10m",
        "spring.datasource.hikari.connection-timeout=1000", "pp.messaging.outbox.poll-interval=1h",
        "rating.room-events.enabled=false"})
@Testcontainers
class RatingCacheTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @MockitoBean
    RatingStatsClient cp;

    @MockitoBean
    ReviewListClient cpReviews;

    @Autowired
    RatingStatsSource ratings;

    @Autowired
    ReviewListSource reviews;

    @Autowired
    RatingRequestLog requestLog;

    @Autowired
    FakeClock clock;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    ObjectMapper json;

    @Autowired
    @Qualifier("ratingWorkers")
    ExecutorService workers;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    OutboxWriter outbox;

    private final UUID provider = UUID.randomUUID();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM provider_rating_cache");
        jdbc.update("DELETE FROM rating_request");
        jdbc.update("DELETE FROM outbox_event");
        clock.now = Instant.parse("2026-12-22T09:00:00Z");
    }

    @Test
    void theApisUseTheCacheAndTheLog() {
        assertThat(ratings).isInstanceOf(CachedRatingStats.class);
        assertThat(reviews).isInstanceOf(LoggedReviewList.class);
    }

    @Test
    void aCachedAnswerSendsNoRequestAndIsExactlyWhatCpSent() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider, 12), 1));

        RatingStatsResult first = ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);
        clock.advance(Duration.ofMinutes(9));
        RatingStatsResult second = ratings.fetch(provider).get(5, TimeUnit.SECONDS);

        verify(cp, times(1)).fetch(eq(provider), any(UUID.class));
        assertThat(second).isInstanceOfSatisfying(RatingStatsResult.Found.class, found -> {
            assertThat(found.attempts()).isZero();
            assertThat(found.statistics()).isEqualTo(((RatingStatsResult.Found) first).statistics());
            assertThat(found.statistics().subcategory(RatingMetric.SERVICE).orElseThrow()
                    .presetOptions().getFirst().percentage()).isEqualByComparingTo("33.3");
            assertThat(found.statistics().subcategory(RatingMetric.ROOM).orElseThrow().average()).isNull();
        });
    }

    @Test
    void anExpiredRowIsAskedAgainAndReplacedByTheNewAnswer() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider, 12), 1));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);

        clock.advance(Duration.ofMinutes(10)); // expires_at is now, so the row is no longer fresh
        answer(new RatingStatsResult.Found("c-2", stats(provider, 20), 1));
        RatingStatsResult refreshed = ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(2);

        verify(cp, times(2)).fetch(eq(provider), any(UUID.class));
        assertThat(((RatingStatsResult.Found) refreshed).statistics().overall().count()).isEqualTo(20);
        assertThat(jdbc.queryForMap("SELECT overall_count, fetched_at FROM provider_rating_cache WHERE provider_id = ?",
                provider)).containsEntry("overall_count", 20)
                .containsEntry("fetched_at", Timestamp.from(Instant.parse("2026-12-22T09:10:00Z")));
        clock.advance(Duration.ofMinutes(9));
        assertThat(ratings.fetch(provider).get(5, TimeUnit.SECONDS).attempts()).isZero(); // the new row is used
    }

    @Test
    void noReplyIsNotCachedAndTheNextCallAsksAgain() throws Exception {
        answer(new RatingStatsResult.Unavailable("c-1", "CP did not reply after 4 attempts", 4));

        RatingStatsResult result = ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);

        assertThat(result).isInstanceOf(RatingStatsResult.Unavailable.class);
        assertThat(cached()).isZero();
        verify(cp, times(2)).fetch(eq(provider), any(UUID.class));
    }

    @Test
    void aRefusalIsNotCached() throws Exception {
        answer(new RatingStatsResult.Refused("c-1", new ReplyError("FORBIDDEN", "not on this platform", false), 1));

        assertThat(ratings.fetch(provider).get(5, TimeUnit.SECONDS)).isInstanceOf(RatingStatsResult.Refused.class);
        assertThat(cached()).isZero();
    }

    @Test
    void anExpiredAnswerIsNotServedWhenCpDoesNotReply() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider, 12), 1));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);
        clock.advance(Duration.ofMinutes(11));
        answer(new RatingStatsResult.Unavailable("c-2", "CP did not reply after 4 attempts", 4));

        assertThat(ratings.fetch(provider).get(5, TimeUnit.SECONDS)).isInstanceOf(RatingStatsResult.Unavailable.class);
    }

    @Test
    void severalMissesForOneProviderShareOneRequest() throws Exception {
        CompletableFuture<RatingStatsResult> reply = new CompletableFuture<>();
        when(cp.fetch(eq(provider), any(UUID.class))).thenReturn(reply);

        CompletableFuture<RatingStatsResult> first = ratings.fetch(provider);
        CompletableFuture<RatingStatsResult> second = ratings.fetch(provider);
        reply.complete(new RatingStatsResult.Found("c-1", stats(provider, 12), 1));

        assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(first.get(5, TimeUnit.SECONDS));
        verify(cp, times(1)).fetch(eq(provider), any(UUID.class));
    }

    @Test
    void aFailedAnswerIsNotSharedWithTheNextCaller() throws Exception {
        // The second caller asks as soon as the first one has CP's "no reply", while the log is still being written.
        CompletableFuture<RatingStatsResult> reply = new CompletableFuture<>();
        when(cp.fetch(eq(provider), any(UUID.class))).thenReturn(reply);
        CompletableFuture<RatingStatsResult> second = ratings.fetch(provider).thenCompose(first -> ratings.fetch(provider));

        reply.complete(new RatingStatsResult.Unavailable("c-1", "CP did not reply after 4 attempts", 4));

        assertThat(second.get(5, TimeUnit.SECONDS)).isInstanceOf(RatingStatsResult.Unavailable.class);
        verify(cp, times(2)).fetch(eq(provider), any(UUID.class));
    }

    @Test
    void applicationConnectionHasFiveSecondSocketTimeout() throws Exception {
        // The pool's connections: a hanging query gives up after 5 s. socketTimeout must reach the driver as text, in
        // seconds; the driver reports it in milliseconds. Flyway's own connection is checked in FlywayConnectionConfigTest.
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getNetworkTimeout()).isEqualTo(5000);
        }
    }

    @Test
    void aCallerThatJoinedARequestThatCouldNotBeSentGetsTheFailureAtOnce() {
        // The messaging client is closed. While the first caller is failing, a second one joins its request.
        AtomicReference<CompletableFuture<RatingStatsResult>> joined = new AtomicReference<>();
        when(cp.fetch(eq(provider), any(UUID.class))).thenAnswer(call -> {
            joined.set(ratings.fetch(provider));
            throw new IllegalStateException("client closed");
        });

        assertThat(catchThrowable(() -> ratings.fetch(provider))).isInstanceOf(IllegalStateException.class);

        assertThat(joined.get()).isCompletedExceptionally();
        verify(cp, times(1)).fetch(eq(provider), any(UUID.class));
    }

    @Test
    void aSlowOlderReplyNeverReplacesANewerOne() throws Exception {
        // Two Rating Service instances: A asks first, B asks a second later, B's answer arrives first.
        CompletableFuture<RatingStatsResult> slowReplyToA = new CompletableFuture<>();
        when(cp.fetch(eq(provider), any(UUID.class))).thenReturn(slowReplyToA);
        CompletableFuture<RatingStatsResult> a = ratings.fetch(provider);
        clock.advance(Duration.ofSeconds(1));
        answer(new RatingStatsResult.Found("c-b", stats(provider, 20), 1));
        CachedRatingStats instanceB = new CachedRatingStats(cp, requestLog, jdbc, json, clock, workers,
                Duration.ofMinutes(10), transactions, outbox);
        instanceB.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);

        // A's reply arrives after B's: stamped with the reply time it would look newer than B's row.
        clock.advance(Duration.ofSeconds(1));
        slowReplyToA.complete(new RatingStatsResult.Found("c-a", stats(provider, 12), 1));
        a.get(5, TimeUnit.SECONDS);
        awaitRecorded(2);

        assertThat(jdbc.queryForObject("SELECT overall_count FROM provider_rating_cache WHERE provider_id = ?",
                Integer.class, provider)).isEqualTo(20);
        // M2-64: only B's answer went to Search; A's older one was not published.
        assertThat(published()).extracting(event -> event.get("ratingCount").asInt()).containsExactly(20);
    }

    @Test
    void aCacheOrLogFailureNeverReachesTheCaller() throws Exception {
        // CP's figures break the cache's own check (no ratings but an average): the row is refused, the answer is not.
        RatingStatistics odd = new RatingStatistics(provider.toString(), new Metric(new BigDecimal("4.0"), 0),
                stats(provider, 0).subcategories());
        answer(new RatingStatsResult.Found("c-1", odd, 1));
        assertThat(ratings.fetch(provider).get(5, TimeUnit.SECONDS)).isInstanceOf(RatingStatsResult.Found.class);
        awaitRecorded(1);
        assertThat(cached()).isZero();
        assertThat(published()).isEmpty(); // the refused row and its event roll back together

        jdbc.execute("ALTER TABLE rating_request RENAME TO rating_request_hidden");
        try {
            clock.advance(Duration.ofMinutes(11));
            answer(new RatingStatsResult.Found("c-2", stats(provider, 12), 1));
            assertThat(ratings.fetch(provider).get(5, TimeUnit.SECONDS)).isInstanceOf(RatingStatsResult.Found.class);
            Thread.sleep(300); // let the failed log writes finish before the table comes back
        } finally {
            jdbc.execute("ALTER TABLE rating_request_hidden RENAME TO rating_request");
        }
    }

    @Test
    void everyRequestIsLoggedWithTheCorrelationIdSentItsAttemptsAndOutcome() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider, 12), 3));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);
        clock.advance(Duration.ofMinutes(11));
        answer(new RatingStatsResult.Unavailable("c-2", "CP did not reply after 4 attempts", 4));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);

        ArgumentCaptor<UUID> sent = ArgumentCaptor.forClass(UUID.class);
        verify(cp, times(2)).fetch(eq(provider), sent.capture());
        List<Map<String, Object>> rows = await(() -> jdbc.queryForList("""
                SELECT correlation_id, scope, status, attempt, replied_at, last_error, provider_platform
                FROM rating_request WHERE provider_id = ? AND status <> 'PENDING' ORDER BY sent_at
                """, provider), 2);
        assertThat(rows).extracting(row -> row.get("correlation_id")).containsExactlyElementsOf(sent.getAllValues());
        assertThat(rows.get(0)).containsEntry("scope", "STATS").containsEntry("status", "SUCCEEDED")
                .containsEntry("attempt", 3).containsEntry("provider_platform", "platform-14");
        assertThat(rows.get(0).get("replied_at")).isNotNull();
        assertThat(rows.get(1)).containsEntry("status", "FAILED").containsEntry("attempt", 4)
                .containsEntry("last_error", "CP did not reply after 4 attempts");
        assertThat(rows.get(1).get("replied_at")).isNull();
    }

    @Test
    void reviewPagesAreLoggedWithTheirOutcomeButNeverCached() throws Exception {
        when(cpReviews.fetch(eq(provider), isNull(), anyInt(), any(UUID.class))).thenReturn(
                CompletableFuture.completedFuture(new ReviewListResult.Found("c-1", new ReviewPage(List.of(), null), 1)));
        when(cpReviews.fetch(eq(provider), eq("stale"), anyInt(), any(UUID.class))).thenReturn(
                CompletableFuture.completedFuture(new ReviewListResult.Refused("c-2",
                        new ReplyError("VALIDATION_ERROR", "cursor is not valid", false), 1)));
        when(cpReviews.fetch(eq(provider), eq("page-2"), anyInt(), any(UUID.class))).thenReturn(
                CompletableFuture.completedFuture(new ReviewListResult.Unavailable("c-3", "no reply", 4)));

        reviews.fetch(provider, null, 10).get(5, TimeUnit.SECONDS);
        reviews.fetch(provider, null, 10).get(5, TimeUnit.SECONDS);
        reviews.fetch(provider, "stale", 10).get(5, TimeUnit.SECONDS);
        reviews.fetch(provider, "page-2", 10).get(5, TimeUnit.SECONDS);

        verify(cpReviews, times(2)).fetch(eq(provider), isNull(), eq(10), any(UUID.class));
        List<Map<String, Object>> rows = await(() -> jdbc.queryForList("""
                SELECT status, last_error, replied_at, attempt FROM rating_request
                WHERE provider_id = ? AND scope = 'REVIEWS' AND status <> 'PENDING'
                """, provider), 4);
        assertThat(rows).extracting(row -> row.get("status"))
                .containsExactlyInAnyOrder("SUCCEEDED", "SUCCEEDED", "FAILED", "FAILED");
        assertThat(rows).filteredOn(row -> "VALIDATION_ERROR".equals(row.get("last_error")))
                .singleElement().satisfies(row -> assertThat(row.get("replied_at")).isNotNull());
        assertThat(rows).filteredOn(row -> "no reply".equals(row.get("last_error")))
                .singleElement().satisfies(row -> {
                    assertThat(row.get("replied_at")).isNull();
                    assertThat(row.get("attempt")).isEqualTo(4);
                });
        assertThat(cached()).isZero();
    }

    @Test
    void logRowsOlderThanTheRetentionAreDeleted() {
        insertLogRow(clock.instant().minus(Duration.ofDays(8)));
        insertLogRow(clock.instant().minus(Duration.ofDays(1)));

        requestLog.deleteOldRows();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM rating_request WHERE provider_id = ?", Integer.class,
                provider)).isOne();
    }

    // ---- M2-64: ratings for Search ----

    @Test
    void aNewAnswerIsPublishedForSearchWithTheSameAverageAndCount() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider, 12), 1));

        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT topic, aggregate_id, event_type FROM outbox_event WHERE aggregate_id = ?", provider.toString());
        assertThat(row).containsEntry("topic", "pp.rating.events").containsEntry("event_type", "provider.rating.updated");
        JsonNode event = published().getFirst();
        assertThat(event.get("providerId").asText()).isEqualTo(provider.toString());
        assertThat(event.get("overallRating").decimalValue()).isEqualByComparingTo("4.25");
        assertThat(event.get("ratingCount").asInt()).isEqualTo(12);
        assertThat(Instant.parse(event.get("refreshedAt").asText())).isEqualTo(Instant.parse("2026-12-22T09:00:00Z"));
    }

    @Test
    void aProviderWithoutReviewsIsPublishedAsNotRatedWithCountZero() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider, 0), 1));

        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);

        JsonNode event = published().getFirst();
        assertThat(event.get("overallRating").isNull()).isTrue(); // never 0 stars
        assertThat(event.get("ratingCount").asInt()).isZero();
    }

    @Test
    void aCachedAnswerIsNotPublishedAgainAndANewerOneIs() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider, 12), 1));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);
        ratings.fetch(provider).get(5, TimeUnit.SECONDS); // from the cache

        clock.advance(Duration.ofMinutes(10));
        answer(new RatingStatsResult.Found("c-2", stats(provider, 20), 1));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(2);

        assertThat(published()).extracting(event -> event.get("ratingCount").asInt()).containsExactly(12, 20);
    }

    @Test
    void noReplyOrARefusalPublishesNothingSoSearchKeepsTheLastRating() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider, 12), 1));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(1);

        clock.advance(Duration.ofMinutes(11));
        answer(new RatingStatsResult.Unavailable("c-2", "CP did not reply after 4 attempts", 4));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(2);
        answer(new RatingStatsResult.Refused("c-3", new ReplyError("FORBIDDEN", "not on this platform", false), 1));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        awaitRecorded(3);

        assertThat(published()).extracting(event -> event.get("ratingCount").asInt()).containsExactly(12);
    }

    /**
     * M2-64 review (Khoa): the cache row and its event are one transaction. An event that cannot be written leaves no
     * cache row either, so Search never misses a rating the cache already has.
     */
    @Test
    void anEventThatCannotBeWrittenLeavesNoCacheRow() throws Exception {
        jdbc.execute("ALTER TABLE outbox_event RENAME TO outbox_event_hidden");
        try {
            answer(new RatingStatsResult.Found("c-1", stats(provider, 12), 1));
            ratings.fetch(provider).get(5, TimeUnit.SECONDS);
            awaitRecorded(1);
            assertThat(cached()).isZero();
        } finally {
            jdbc.execute("ALTER TABLE outbox_event_hidden RENAME TO outbox_event");
        }
    }

    /** The payloads of this provider's events in the outbox, oldest first. */
    private List<JsonNode> published() throws Exception {
        List<JsonNode> events = new java.util.ArrayList<>();
        for (String envelope : jdbc.queryForList(
                "SELECT payload::text FROM outbox_event WHERE aggregate_id = ? ORDER BY seq", String.class,
                provider.toString())) {
            events.add(json.readTree(envelope).get("payload"));
        }
        return events;
    }

    // ---- Helpers ----

    private void answer(RatingStatsResult result) {
        when(cp.fetch(eq(provider), any(UUID.class))).thenReturn(CompletableFuture.completedFuture(result));
    }

    private int cached() {
        return jdbc.queryForObject("SELECT count(*) FROM provider_rating_cache WHERE provider_id = ?",
                Integer.class, provider);
    }

    /**
     * Callers get CP's answer before the cache and the log are written. The log is written after the cache, so once
     * {@code requests} requests are logged with their outcome, their cache writes are done.
     */
    private void awaitRecorded(int requests) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (recorded() < requests && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(recorded()).as("requests logged with their outcome").isEqualTo(requests);
    }

    private int recorded() {
        return jdbc.queryForObject("SELECT count(*) FROM rating_request WHERE provider_id = ? AND status <> 'PENDING'",
                Integer.class, provider);
    }

    private void insertLogRow(Instant sentAt) {
        jdbc.update("""
                INSERT INTO rating_request (correlation_id, provider_id, provider_platform, scope, status, attempt,
                                            next_retry_at, sent_at, replied_at)
                VALUES (?, ?, 'platform-14', 'STATS', 'SUCCEEDED', 1, NULL, ?, ?)
                """, UUID.randomUUID(), provider, Timestamp.from(sentAt), Timestamp.from(sentAt));
    }

    /** The log is written on the rating workers, so wait for the expected rows. */
    private static List<Map<String, Object>> await(Supplier<List<Map<String, Object>>> query, int count)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        List<Map<String, Object>> rows = query.get();
        while (rows.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(50);
            rows = query.get();
        }
        return rows;
    }

    /** The CP contract's CP-02 example: Room has no ratings yet. */
    private static RatingStatistics stats(UUID provider, int count) {
        Metric overall = count == 0 ? new Metric(null, 0) : new Metric(new BigDecimal("4.25"), count);
        return new RatingStatistics(provider.toString(), overall, Map.of(
                "SERVICE", new Subcategory(new BigDecimal("4.5"), count, List.of(
                        new PresetOption("svc-high-1", "Quick service", "4-5", 4, new BigDecimal("33.3")))),
                "FRIENDLINESS", new Subcategory(new BigDecimal("4.0"), count, List.of()),
                "ROOM", new Subcategory(null, 0, List.of())));
    }

    /** A clock the test moves on. */
    static class FakeClock extends Clock {

        volatile Instant now = Instant.parse("2026-12-22T09:00:00Z");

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
    static class Time {

        @Bean
        @Primary
        FakeClock fakeClock() {
            return new FakeClock();
        }
    }
}
