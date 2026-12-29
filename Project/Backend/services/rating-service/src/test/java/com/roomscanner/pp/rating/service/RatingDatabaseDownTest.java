package com.roomscanner.pp.rating.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.roomscanner.pp.rating.cp.RatingStatistics;
import com.roomscanner.pp.rating.cp.RatingStatistics.Metric;
import com.roomscanner.pp.rating.cp.RatingStatistics.Subcategory;
import com.roomscanner.pp.rating.cp.RatingStatsClient;
import com.roomscanner.pp.rating.cp.RatingStatsResult;
import com.roomscanner.pp.rating.cp.RatingStatsSource;
import com.roomscanner.pp.rating.cp.ReviewListClient;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-38c with the Rating database closed while CP is answering: callers still get CP's answer at once, and the
 * thread that delivers CP's reply (pp-messaging's reply listener) is not held by the cache or the log.
 *
 * <p>Its own class and database: closing the database leaves dead connections in this context's Hikari pool, and they
 * must never reach RatingCacheTest. The pool is evicted after the database is closed, so every write really has to
 * wait for a new connection (1 s here) instead of failing at once on a dead one.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "pp.messaging.reply-topics=",
        "pp.messaging.outbox.poll-interval=1h",
        "rating.room-events.enabled=false",
        "spring.datasource.hikari.connection-timeout=1000"})
@Testcontainers
class RatingDatabaseDownTest {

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
    DataSource dataSource;

    private final UUID provider = UUID.randomUUID();

    @Test
    void callersGetCpsAnswerAtOnceAndTheReplyThreadIsNotHeldWhileTheDatabaseIsDown() throws Exception {
        CompletableFuture<RatingStatsResult> reply = new CompletableFuture<>();
        when(cp.fetch(eq(provider), any(UUID.class))).thenReturn(reply);
        CompletableFuture<RatingStatsResult> first = ratings.fetch(provider);
        CompletableFuture<RatingStatsResult> joined = ratings.fetch(provider); // shares the first request

        try (Connection admin = adminConnection(); Statement sql = admin.createStatement()) {
            closeDatabase(sql);
            try {
                long start = System.nanoTime();
                reply.complete(new RatingStatsResult.Found("c-1", stats(provider), 1)); // pp-messaging's thread
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(200));

                // Both callers have CP's answer long before a write could get a connection (1 s).
                assertThat(first.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(RatingStatsResult.Found.class);
                assertThat(joined.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(RatingStatsResult.Found.class);

                // A new page load with the database down: the cache cannot be read, CP still answers.
                UUID other = UUID.randomUUID();
                when(cp.fetch(eq(other), any(UUID.class))).thenReturn(CompletableFuture.completedFuture(
                        new RatingStatsResult.Found("c-2", stats(other), 1)));
                assertThat(ratings.fetch(other).get(10, TimeUnit.SECONDS)).isInstanceOf(RatingStatsResult.Found.class);
            } finally {
                openDatabase(sql);
                evictPool();
            }
        }
    }

    /** Drops the pool's connections (dead after the database closed), so the next borrow opens a new one. */
    private void evictPool() {
        ((HikariDataSource) dataSource).getHikariPoolMXBean().softEvictConnections();
    }

    private static Connection adminConnection() throws Exception {
        String url = postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/postgres");
        return DriverManager.getConnection(url, postgres.getUsername(), postgres.getPassword());
    }

    private void closeDatabase(Statement sql) throws Exception {
        sql.execute("ALTER DATABASE " + postgres.getDatabaseName() + " ALLOW_CONNECTIONS false");
        sql.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '"
                + postgres.getDatabaseName() + "' AND pid <> pg_backend_pid()");
        evictPool();
    }

    private static void openDatabase(Statement sql) throws Exception {
        sql.execute("ALTER DATABASE " + postgres.getDatabaseName() + " ALLOW_CONNECTIONS true");
    }

    private static RatingStatistics stats(UUID provider) {
        return new RatingStatistics(provider.toString(), new Metric(new BigDecimal("4.25"), 12), Map.of(
                "SERVICE", new Subcategory(new BigDecimal("4.5"), 12, List.of()),
                "FRIENDLINESS", new Subcategory(new BigDecimal("4.0"), 12, List.of()),
                "ROOM", new Subcategory(null, 0, List.of())));
    }
}
