package com.roomscanner.pp.rating.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roomscanner.pp.messaging.ReplyError;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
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
 * M2-38c on a real PostgreSQL with a fake clock and a fake CP: a cached answer sends no request, an expired one asks
 * again, failures are never cached, and every request is logged in rating_request. CP over Kafka is covered by
 * RatingStatsKafkaTest.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "pp.messaging.reply-topics=", "rating.cache.ttl=10m"})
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
    FakeClock clock;

    @Autowired
    JdbcTemplate jdbc;

    private final UUID provider = UUID.randomUUID();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM provider_rating_cache");
        jdbc.update("DELETE FROM rating_request");
        clock.now = Instant.parse("2026-12-22T09:00:00Z");
    }

    @Test
    void theSummaryApiUsesTheCache() {
        assertThat(ratings).isInstanceOf(CachedRatingStats.class);
        assertThat(reviews).isInstanceOf(LoggedReviewList.class);
    }

    @Test
    void aCachedAnswerSendsNoRequestAndIsExactlyWhatCpSent() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider), 1));

        RatingStatsResult first = ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        clock.advance(Duration.ofMinutes(9));
        RatingStatsResult second = ratings.fetch(provider).get(5, TimeUnit.SECONDS);

        verify(cp, times(1)).fetch(eq(provider), any(UUID.class));
        assertThat(second).isInstanceOfSatisfying(RatingStatsResult.Found.class, found -> {
            assertThat(found.attempts()).isZero();
            assertThat(found.statistics()).isEqualTo(((RatingStatsResult.Found) first).statistics());
            assertThat(found.statistics().subcategory(com.roomscanner.pp.rating.cp.RatingMetric.SERVICE)
                    .orElseThrow().presetOptions().getFirst().percentage()).isEqualByComparingTo("33.3");
            assertThat(found.statistics().subcategory(com.roomscanner.pp.rating.cp.RatingMetric.ROOM)
                    .orElseThrow().average()).isNull();
        });
        assertThat(jdbc.queryForObject("SELECT overall_count FROM provider_rating_cache WHERE provider_id = ?",
                Integer.class, provider)).isEqualTo(12);
    }

    @Test
    void afterTheTtlCpIsAskedAgain() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider), 1));

        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        clock.advance(Duration.ofMinutes(10)); // expires_at is now, so the row is no longer fresh
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);

        verify(cp, times(2)).fetch(eq(provider), any(UUID.class));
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
        answer(new RatingStatsResult.Found("c-1", stats(provider), 1));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        clock.advance(Duration.ofMinutes(11));
        answer(new RatingStatsResult.Unavailable("c-2", "CP did not reply after 4 attempts", 4));

        assertThat(ratings.fetch(provider).get(5, TimeUnit.SECONDS)).isInstanceOf(RatingStatsResult.Unavailable.class);
    }

    @Test
    void everyRequestIsLoggedWithItsAttemptsAndOutcome() throws Exception {
        answer(new RatingStatsResult.Found("c-1", stats(provider), 3));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);
        clock.advance(Duration.ofMinutes(11));
        answer(new RatingStatsResult.Unavailable("c-2", "CP did not reply after 4 attempts", 4));
        ratings.fetch(provider).get(5, TimeUnit.SECONDS);

        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT scope, status, attempt, replied_at, last_error, provider_platform FROM rating_request
                WHERE provider_id = ? ORDER BY sent_at
                """, provider);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("scope", "STATS").containsEntry("status", "SUCCEEDED")
                .containsEntry("attempt", 3).containsEntry("provider_platform", "platform-14");
        assertThat(rows.get(0).get("replied_at")).isNotNull();
        assertThat(rows.get(1)).containsEntry("status", "FAILED").containsEntry("attempt", 4)
                .containsEntry("last_error", "CP did not reply after 4 attempts");
        assertThat(rows.get(1).get("replied_at")).isNull();
    }

    @Test
    void reviewPagesAreLoggedButNeverCached() throws Exception {
        when(cpReviews.fetch(eq(provider), isNull(), anyInt(), any(UUID.class))).thenReturn(
                CompletableFuture.completedFuture(new ReviewListResult.Found("c-1", new ReviewPage(List.of(), null), 1)));

        reviews.fetch(provider, null, 10).get(5, TimeUnit.SECONDS);
        reviews.fetch(provider, null, 10).get(5, TimeUnit.SECONDS);

        verify(cpReviews, times(2)).fetch(eq(provider), isNull(), eq(10), any(UUID.class));
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM rating_request WHERE provider_id = ? AND scope = 'REVIEWS' AND status = 'SUCCEEDED'",
                Integer.class, provider)).isEqualTo(2);
        assertThat(cached()).isZero();
    }

    // ---- Helpers ----

    private void answer(RatingStatsResult result) {
        when(cp.fetch(eq(provider), any(UUID.class))).thenReturn(CompletableFuture.completedFuture(result));
    }

    private int cached() {
        return jdbc.queryForObject("SELECT count(*) FROM provider_rating_cache WHERE provider_id = ?",
                Integer.class, provider);
    }

    /** The CP contract's CP-02 example: Room has no ratings yet. */
    private static RatingStatistics stats(UUID provider) {
        return new RatingStatistics(provider.toString(), new Metric(new BigDecimal("4.25"), 12), Map.of(
                "SERVICE", new Subcategory(new BigDecimal("4.5"), 12, List.of(
                        new PresetOption("SERVICE_FAST_CHECKIN", "Fast check-in", "POSITIVE", 4, new BigDecimal("33.3")))),
                "FRIENDLINESS", new Subcategory(new BigDecimal("4.0"), 12, List.of()),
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
