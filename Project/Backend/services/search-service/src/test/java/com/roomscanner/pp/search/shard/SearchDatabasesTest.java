package com.roomscanner.pp.search.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.roomscanner.pp.search.SearchDatabasesTestSupport;
import com.roomscanner.pp.search.shard.SearchDatabaseProperties.Connection;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class SearchDatabasesTest extends SearchDatabasesTestSupport {

    private static final Connection NOBODY_LISTENS =
            new Connection("jdbc:postgresql://localhost:1/search", "search", "search");

    @Test
    void aNewCountryNeedsOnlyConfiguration() {
        createDatabase("search_jp");

        try (SearchDatabases databases = with(Map.of("JP", connection("search_jp")))) {
            var japan = new SearchShardRouter(databases).forCountry("JP");
            addRoom(japan, "JP", "Sakura");

            assertThat(japan.queryForObject("SELECT count(*) FROM search_listing", Integer.class)).isEqualTo(1);
        }
    }

    @Test
    void anExistingCountryKeepsItsRatingsWhenTheyGetTwoDecimals() {
        createDatabase("search_upgrade");
        Connection old = connection("search_upgrade");
        Flyway.configure().dataSource(old.url(), old.username(), old.password()).locations("classpath:db/country")
                .placeholders(Map.of("country", "SG")).baselineOnMigrate(true).baselineVersion("0").target("2")
                .load().migrate();
        UUID provider = UUID.randomUUID();
        new JdbcTemplate(new DriverManagerDataSource(old.url(), old.username(), old.password())).update(
                "INSERT INTO search_provider_rating VALUES (?, 4.6, 10, now()), (?, NULL, 0, now())",
                provider, UUID.randomUUID());

        try (SearchDatabases databases = with(Map.of("SG", old))) {
            var singapore = new SearchShardRouter(databases).forCountry("SG");
            String rating = "SELECT overall_rating FROM search_provider_rating WHERE provider_id = ?";
            assertThat(singapore.queryForObject(rating, BigDecimal.class, provider)).isEqualTo("4.60");
            assertThat(singapore.queryForObject(
                    "SELECT count(*) FROM search_provider_rating WHERE overall_rating IS NULL", Integer.class)).isEqualTo(1);

            singapore.update("UPDATE search_provider_rating SET overall_rating = 4.64 WHERE provider_id = ?", provider);
            assertThat(singapore.queryForObject(rating, BigDecimal.class, provider)).isEqualTo("4.64");
            for (String wrong : List.of("5.01", "-0.01")) {
                assertThatThrownBy(() -> singapore.update("UPDATE search_provider_rating SET overall_rating = ?::numeric",
                        wrong)).as(wrong).isInstanceOf(DataIntegrityViolationException.class);
            }
        }
    }

    @Test
    void oneCountryDownLeavesTheOtherWorking() {
        try (SearchDatabases databases = with(Map.of("VN", NOBODY_LISTENS, "US", connection("search_us")))) {
            var router = new SearchShardRouter(databases);

            assertThat(router.forCountry("US").queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
            assertThatThrownBy(() -> router.forCountry("VN"))
                    .isInstanceOf(SearchDatabaseUnavailableException.class).hasMessageContaining("VN");

            Health health = new SearchDatabasesHealthIndicator(databases).health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails()).containsEntry("VN", "DOWN").containsEntry("US", "UP")
                    .containsEntry("directory", "UP");
        }
    }

    @Test
    void aDirectoryThatIsDownStopsOnlyTheRoomLookup() {
        var properties = new SearchDatabaseProperties(NOBODY_LISTENS, Map.of("US", connection("search_us")));
        try (SearchDatabases databases = new SearchDatabases(properties)) {
            var router = new SearchShardRouter(databases);

            assertThat(router.forCountry("US").queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
            assertThatThrownBy(() -> router.forRoom(UUID.randomUUID()))
                    .isInstanceOf(SearchDatabaseUnavailableException.class);
        }
    }

    @Test
    void aDatabaseThatWasDownAtStartIsUsedOnceItIsBack() {
        try (SearchDatabases databases = with(Map.of("VN", connection("search_late")))) { // does not exist yet
            var router = new SearchShardRouter(databases);
            assertThatThrownBy(() -> router.forCountry("VN")).isInstanceOf(SearchDatabaseUnavailableException.class);
            assertThat(new SearchDatabasesHealthIndicator(databases).health().getStatus()).isEqualTo(Status.DOWN);

            createDatabase("search_late");
            databases.startMissing();

            addRoom(router.forCountry("VN"), "VN", "Lotus");
            assertThat(new SearchDatabasesHealthIndicator(databases).health().getStatus()).isEqualTo(Status.UP);
        }
    }

    @Test
    void aDatabaseThatStopsAnsweringIsReportedQuicklyAndLeavesTheOtherWorking() throws InterruptedException {
        try (var vietnam = new PostgreSQLContainer<>("postgres:17-alpine")) {
            vietnam.start();
            var url = new Connection(vietnam.getJdbcUrl(), vietnam.getUsername(), vietnam.getPassword());
            try (SearchDatabases databases = with(Map.of("VN", url, "US", connection("search_us")))) {
                var indicator = new SearchDatabasesHealthIndicator(databases);
                assertThat(indicator.health().getDetails()).containsEntry("VN", "UP");

                var docker = vietnam.getDockerClient();
                docker.pauseContainerCmd(vietnam.getContainerId()).exec(); // connections stay open, nobody answers
                Thread.sleep(600); // the pool tests only connections that were idle for half a second
                try {
                    Health health = assertTimeout(Duration.ofSeconds(3), indicator::health); // the Dockerfile's limit
                    assertThat(health.getStatus()).isEqualTo(Status.UP);
                    assertThat(health.getDetails()).containsEntry("VN", "DOWN").containsEntry("US", "UP");
                } finally {
                    docker.unpauseContainerCmd(vietnam.getContainerId()).exec();
                }
            }
        }
    }

    @Test
    void databasesThatHangAtStartAreWaitedForTogether() throws IOException {
        // Accepts connections and never answers, so each one costs the 5 s login limit.
        try (var silent = new ServerSocket(0)) {
            var hangs = new Connection("jdbc:postgresql://localhost:" + silent.getLocalPort() + "/search", "a", "b");

            assertTimeout(Duration.ofSeconds(9), () -> {
                try (var databases = with(Map.of("JP", hangs, "KR", hangs, "US", connection("search_us")))) {
                    assertThat(new SearchShardRouter(databases).forCountry("US")).isNotNull();
                }
            });
        }
    }

    @Test
    void aSlowStatementIsCutOff() {
        var unitedStates = ROUTER.forCountry("US");

        assertTimeout(Duration.ofSeconds(4), () -> assertThatThrownBy(() -> unitedStates.execute("SELECT pg_sleep(6)"))
                .isInstanceOf(DataAccessException.class));
    }

    @Test
    void closingClosesThePoolsAndStopsTheRetries() {
        SearchDatabases databases = with(Map.of("VN", connection("search_after_close"), "US", connection("search_us")));
        var router = new SearchShardRouter(databases);
        var unitedStates = router.forCountry("US");

        databases.close();
        createDatabase("search_after_close");
        databases.startMissing();

        assertThatThrownBy(() -> router.forCountry("VN")).isInstanceOf(SearchDatabaseUnavailableException.class);
        assertThatThrownBy(() -> unitedStates.execute("SELECT 1")).isInstanceOf(DataAccessException.class);
    }

    private static SearchDatabases with(Map<String, Connection> countries) {
        return new SearchDatabases(new SearchDatabaseProperties(connection("search_directory"), countries));
    }
}
