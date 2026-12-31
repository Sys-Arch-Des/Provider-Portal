package com.roomscanner.pp.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.messaging.autoconfigure.PpMessagingProperties;
import com.roomscanner.pp.rating.domain.ProviderRatingCache;
import com.roomscanner.pp.rating.domain.RatingRequest;
import com.roomscanner.pp.rating.domain.RatingRequestStatus;
import com.roomscanner.pp.rating.domain.RatingScope;
import com.roomscanner.pp.rating.repository.ProviderRatingCacheRepository;
import com.roomscanner.pp.rating.repository.RatingRequestRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Starts the app against a real PostgreSQL: Flyway runs V1, Hibernate validates the entities,
 * and the CHECK constraints from the ERD are exercised.
 */
// No Kafka here: an empty reply-topic list keeps the CP reply listener off, and the outbox relay waits an hour.
@SpringBootTest(properties = {"eureka.client.enabled=false", "pp.messaging.reply-topics=",
        "pp.messaging.outbox.poll-interval=1h",
        "rating.room-events.enabled=false"})
@Testcontainers
class RatingSchemaTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    ProviderRatingCacheRepository cacheRepository;

    @Autowired
    RatingRequestRepository requestRepository;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PpMessagingProperties messaging;

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private final UUID provider = UUID.randomUUID();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM rating_request");
        jdbc.update("DELETE FROM provider_rating_cache");
    }

    /** Pins decision D1 for CP-02 and CP-03: a setting in application.yml must not change it unnoticed. */
    @Test
    void cpRequestsUseDecisionD1() {
        assertThat(messaging.getRetry().getMaxResends()).isEqualTo(3);
        assertThat(messaging.getRetry().getReplyTimeout()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void savesStatisticsCommentsAndNoRatingsCase() {
        UUID newProvider = UUID.randomUUID();
        cacheRepository.save(new ProviderRatingCache(provider, new BigDecimal("4.30"), 128,
                "{\"SERVICE\":{\"average\":4.5,\"count\":128}}",
                "[{\"comment\":\"Great stay\",\"rating\":5}]", now, now.plusSeconds(600)));
        cacheRepository.save(new ProviderRatingCache(newProvider, null, 0, "{}", "[]", now, now.plusSeconds(600)));

        ProviderRatingCache stored = cacheRepository.findById(provider).orElseThrow();
        assertThat(stored.getOverallAverage()).isEqualByComparingTo("4.30");
        assertThat(stored.getComments()).contains("Great stay");
        assertThat(stored.isFresh(now)).isTrue();
        assertThat(cacheRepository.findById(newProvider).orElseThrow().getOverallAverage()).isNull();
    }

    @Test
    void rejectsZeroAverageWhenThereAreNoRatings() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO provider_rating_cache (provider_id, overall_average, overall_count, fetched_at, expires_at)"
                        + " VALUES (?, 0, 0, now(), now() + interval '10 minutes')", UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsExpiryBeforeFetch() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO provider_rating_cache (provider_id, overall_count, fetched_at, expires_at)"
                        + " VALUES (?, 0, now(), now() - interval '1 minute')", UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void findsPendingRequestsThatAreDue() {
        UUID due = UUID.randomUUID();
        requestRepository.save(new RatingRequest(due, provider, "platform-13", RatingScope.STATS,
                now, now.minusSeconds(1)));
        requestRepository.save(new RatingRequest(UUID.randomUUID(), provider, "platform-13", RatingScope.REVIEWS,
                now, now.plusSeconds(5)));

        assertThat(requestRepository.findByStatusAndNextRetryAtBefore(RatingRequestStatus.PENDING, now))
                .extracting(RatingRequest::getCorrelationId)
                .containsExactly(due);
    }

    @Test
    void replyMarksTheRequestDone() {
        UUID id = UUID.randomUUID();
        RatingRequest request = requestRepository.saveAndFlush(new RatingRequest(id, provider, "platform-13",
                RatingScope.STATS, now, now.plusSeconds(5)));
        request.markReplied(now.plusSeconds(1));
        requestRepository.saveAndFlush(request);

        RatingRequest stored = requestRepository.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(RatingRequestStatus.SUCCEEDED);
        assertThat(stored.getSentAt()).isEqualTo(now);
        assertThat(stored.getRepliedAt()).isEqualTo(now.plusSeconds(1));
    }

    @Test
    void rejectsSucceededRequestWithoutReplyTime() {
        UUID id = UUID.randomUUID();
        requestRepository.saveAndFlush(new RatingRequest(id, provider, "platform-13", RatingScope.STATS,
                now, now.plusSeconds(5)));

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE rating_request SET status = 'SUCCEEDED', next_retry_at = NULL WHERE correlation_id = ?", id))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsMoreThanFourAttempts() {
        UUID id = UUID.randomUUID();
        requestRepository.saveAndFlush(new RatingRequest(id, provider, "platform-13", RatingScope.STATS,
                now, now.plusSeconds(5)));

        assertThatThrownBy(() -> jdbc.update("UPDATE rating_request SET attempt = 5 WHERE correlation_id = ?", id))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsPendingRequestWithoutRetryTime() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO rating_request (correlation_id, provider_id, provider_platform, scope)"
                        + " VALUES (?, ?, 'platform-13', 'STATS')", UUID.randomUUID(), provider))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
