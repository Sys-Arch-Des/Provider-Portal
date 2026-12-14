package com.roomscanner.pp.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.rating.domain.ProviderRatingCache;
import com.roomscanner.pp.rating.domain.RatingRequest;
import com.roomscanner.pp.rating.domain.RatingRequestStatus;
import com.roomscanner.pp.rating.domain.RatingScope;
import com.roomscanner.pp.rating.repository.ProviderRatingCacheRepository;
import com.roomscanner.pp.rating.repository.RatingRequestRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
@SpringBootTest(properties = "eureka.client.enabled=false")
@Testcontainers
class RatingSchemaTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    ProviderRatingCacheRepository cacheRepository;

    @Autowired
    RatingRequestRepository requestRepository;

    @Autowired
    JdbcTemplate jdbc;

    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM rating_request");
        jdbc.update("DELETE FROM provider_rating_cache");
    }

    @Test
    void savesStatisticsAndNoRatingsCase() {
        cacheRepository.save(new ProviderRatingCache("p-1", new BigDecimal("4.30"), 128,
                "{\"SERVICE\":{\"average\":4.5,\"count\":128}}", now, now.plusSeconds(600)));
        cacheRepository.save(new ProviderRatingCache("p-new", null, 0, "{}", now, now.plusSeconds(600)));

        ProviderRatingCache stored = cacheRepository.findById("p-1").orElseThrow();
        assertThat(stored.getOverallAverage()).isEqualByComparingTo("4.30");
        assertThat(stored.isFresh(now)).isTrue();
        assertThat(cacheRepository.findById("p-new").orElseThrow().getOverallAverage()).isNull();
    }

    @Test
    void rejectsZeroAverageWhenThereAreNoRatings() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO provider_rating_cache (provider_id, overall_average, overall_count, fetched_at, expires_at)"
                        + " VALUES ('p-x', 0, 0, now(), now() + interval '10 minutes')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsExpiryBeforeFetch() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO provider_rating_cache (provider_id, overall_count, fetched_at, expires_at)"
                        + " VALUES ('p-x', 0, now(), now() - interval '1 minute')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void findsPendingRequestsThatAreDue() {
        requestRepository.save(new RatingRequest("due", "p-1", "platform-13", RatingScope.STATS,
                now, now.minusSeconds(1)));
        requestRepository.save(new RatingRequest("later", "p-1", "platform-13", RatingScope.REVIEWS,
                now, now.plusSeconds(5)));

        assertThat(requestRepository.findByStatusAndNextRetryAtBefore(RatingRequestStatus.PENDING, now))
                .extracting(RatingRequest::getCorrelationId)
                .containsExactly("due");
    }

    @Test
    void rejectsMoreThanFourAttempts() {
        requestRepository.saveAndFlush(new RatingRequest("abc", "p-1", "platform-13", RatingScope.STATS,
                now, now.plusSeconds(5)));

        assertThatThrownBy(() -> jdbc.update("UPDATE rating_request SET attempt = 5 WHERE correlation_id = 'abc'"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void rejectsPendingRequestWithoutRetryTime() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO rating_request (correlation_id, provider_id, provider_platform, scope)"
                        + " VALUES ('def', 'p-1', 'platform-13', 'STATS')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
