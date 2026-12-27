package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * A shard that stops answering without closing its connections. The gateway waits 5 seconds for a sign-in and then
 * blames this instance (PP-LOGIN-U06), which would also stop sign-in for accounts on the shard that still works.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
class FrozenShardTest {
    private static final Duration BEFORE_THE_GATEWAY_GIVES_UP = Duration.ofMillis(4_500);

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final PostgreSQLContainer<?> SHARD_2 = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("account_shard_2");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", "revocation-test");

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;
    @Autowired AccountDatabaseMigrator migrator;

    @DynamicPropertySource
    static void stores(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        registry.add("account.database.shard2.url", SHARD_2::getJdbcUrl);
        registry.add("account.session.access-key", TestKeys::random);
        registry.add("account.session.refresh-key", TestKeys::random);
        registry.add("account.session.revocation-redis.host", REDIS::getHost);
        registry.add("account.session.revocation-redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("account.session.revocation-redis.password", () -> "revocation-test");
    }

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        var client = new JdkClientHttpRequestFactory();
        client.setReadTimeout(Duration.ofSeconds(10)); // so a sign-in without an answer fails the test and does not hang it
        rest.getRestTemplate().setRequestFactory(client);
    }

    @Test
    void aFrozenShardIsReportedInTimeAndTheOtherShardKeepsSigningIn() throws Exception {
        Account vietnam = accounts.activeAccount(1);
        Account unitedStates = accounts.activeAccount(2);
        assertThat(signIn(unitedStates).getStatusCode()).isEqualTo(HttpStatus.OK);
        Thread.sleep(600); // the pool checks a connection only after half a second without use

        whileFrozen(SHARD_2, () -> {
            for (int i = 0; i < 3; i++) {
                assertReportedInTime(unitedStates);
            }
            assertThat(signIn(vietnam).getStatusCode()).isEqualTo(HttpStatus.OK);
        });
        assertThat(signIn(unitedStates).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aFrozenDirectoryIsReportedInTime() throws Exception {
        Account account = accounts.activeAccount(2);
        assertThat(signIn(account).getStatusCode()).isEqualTo(HttpStatus.OK);
        Thread.sleep(600);

        whileFrozen(POSTGRES, () -> assertReportedInTime(account));

        assertThat(signIn(account).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aQueryThatNeverReturnsIsReportedInTime() throws Exception {
        Account account = accounts.activeAccount(2);

        try (var other = lock("SELECT 1 FROM provider_account WHERE account_id = '" + account.id() + "' FOR UPDATE")) {
            assertReportedInTime(account);
        }

        assertThat(signIn(account).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /** Two instances may start together, and a migration may wait for the other one or simply take long. */
    @Test
    void aMigrationMayTakeLongerThanASignIn() throws Exception {
        CompletableFuture<Void> migration;
        try (var other = lock("LOCK TABLE flyway_schema_history IN ACCESS EXCLUSIVE MODE")) {
            migration = CompletableFuture.runAsync(migrator::migrate);
            Thread.sleep(4_000);
            assertThat(migration).isNotDone();
        }

        assertThat(migration).succeedsWithin(Duration.ofSeconds(10));
    }

    /** Otherwise the service would hang while starting, without an error. */
    @Test
    void aMigrationGivesUpOnAFrozenDatabase() {
        whileFrozen(SHARD_2, () -> assertThat(CompletableFuture.runAsync(migrator::migrate))
                .failsWithin(Duration.ofSeconds(10))
                .withThrowableOfType(ExecutionException.class)); // failed by itself, and not still running
    }

    private static void whileFrozen(GenericContainer<?> database, Runnable check) {
        var docker = database.getDockerClient();
        docker.pauseContainerCmd(database.getContainerId()).exec();
        try {
            check.run();
        } finally {
            docker.unpauseContainerCmd(database.getContainerId()).exec();
        }
    }

    private void assertReportedInTime(Account account) {
        long start = System.nanoTime();
        var response = signIn(account);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().path("error").path("code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(BEFORE_THE_GATEWAY_GIVES_UP);
    }

    private ResponseEntity<JsonNode> signIn(Account account) {
        return rest.postForEntity("/api/v1/auth/login",
                Map.of("identifier", account.email(), "password", AccountFixtures.PASSWORD), JsonNode.class);
    }

    /** Holds a lock on shard 2 until the returned connection is closed. */
    private static Connection lock(String sql) throws SQLException {
        var connection = DriverManager.getConnection(SHARD_2.getJdbcUrl(), SHARD_2.getUsername(), SHARD_2.getPassword());
        connection.setAutoCommit(false);
        connection.createStatement().execute(sql);
        return connection;
    }
}
