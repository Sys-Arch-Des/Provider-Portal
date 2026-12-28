package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * What a signed-in provider can do while the clean-up of an account move has stopped (#308). A database trigger stops
 * it, and the recovery job finishes it. The Gateway asks {@code /api/v1/auth/session} before every request.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
@DirtiesContext // its timed jobs would wait for the stopped database when all tests end
class SessionDuringMoveTest {
    private static final String PROFILE = "/api/v1/providers/me/profile";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", "revocation-test");

    private static final String ACCESS_KEY = TestKeys.random();
    private static final String REFRESH_KEY = TestKeys.random();

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;
    @Autowired AccountMover mover;

    @DynamicPropertySource
    static void stores(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        registry.add("account.session.access-key", () -> ACCESS_KEY);
        registry.add("account.session.refresh-key", () -> REFRESH_KEY);
        registry.add("account.session.revocation-redis.host", REDIS::getHost);
        registry.add("account.session.revocation-redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("account.session.revocation-redis.password", () -> "revocation-test");
    }

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @Test
    void theProviderKeepsReadingUntilRecoveryFinishesTheMove() {
        Account account = accounts.activeAccount(1);
        JsonNode tokens = signIn(account);
        moveToUsWithoutCleanUp(account, accounts.shard2, "BEFORE UPDATE", "shard_account_guard");
        assertThat(guard(accounts.shard2, account)).isEqualTo("STAGED");

        // The Gateway lets every page load, and only changes to the session and the account have to wait.
        var session = session(tokens);
        assertThat(session.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(session.getBody().path("accountId").asText()).isEqualTo(account.id().toString());
        assertThat(profile(HttpMethod.GET, account, null).getBody().path("countryOfResidence").asText()).isEqualTo("US");
        assertUnavailable(withRefreshToken("refresh", tokens));
        assertUnavailable(withRefreshToken("logout", tokens));
        var edit = profile(HttpMethod.PATCH, account, Map.of("city", "Austin"));
        assertThat(edit.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
        assertThat(edit.getBody().at("/error/code").asText()).isEqualTo("ACCOUNT_MIGRATING");

        backdateMove(account);
        mover.recoverMoves();

        assertThat(guard(accounts.shard2, account)).isEqualTo("SERVING");
        assertThat(session(tokens).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(withRefreshToken("refresh", tokens).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(session(tokens).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED); // replaced by the refresh
    }

    /**
     * The request read the old shard just before the switch, so both work on the same rows. The clean-up waits for the
     * guard first and the request second. A deadlock ends the request with the same 503, so only the database's log
     * shows it.
     */
    @ParameterizedTest
    @CsvSource({"refresh, 200", "logout, 204"})
    void aRequestThatMeetsTheCleanUpDoesNotDeadlock(String action, int afterwards) throws Exception {
        Account account = accounts.activeAccount(1);
        JsonNode tokens = signIn(account);
        moveToUsWithoutCleanUp(account, accounts.shard1, "BEFORE DELETE", "provider_account");
        backdateMove(account);
        accounts.recordShard(account, 1);

        CompletableFuture<Void> cleanUp;
        CompletableFuture<ResponseEntity<JsonNode>> request;
        try (Connection holder = accounts.shard1.getDataSource().getConnection()) {
            holder.setAutoCommit(false);
            try (var lock = holder.prepareStatement("SELECT 1 FROM shard_account_guard WHERE account_id = ? FOR UPDATE")) {
                lock.setObject(1, account.id());
                lock.executeQuery().close();
            }
            cleanUp = CompletableFuture.runAsync(mover::recoverMoves);
            awaitLockWaits(1);
            request = CompletableFuture.supplyAsync(() -> withRefreshToken(action, tokens));
            awaitLockWaits(2);
            holder.rollback();
        }
        cleanUp.get(30, TimeUnit.SECONDS);

        assertUnavailable(request.get(30, TimeUnit.SECONDS)); // the account is gone here, and a repeat finds it
        assertThat(moveState(account)).isEqualTo("CLEANED");
        assertThat(POSTGRES.getLogs()).doesNotContain("deadlock detected");
        accounts.recordShard(account, 2);
        assertThat(withRefreshToken(action, tokens).getStatusCode().value()).isEqualTo(afterwards);
    }

    /** Moves the account to shard 2. The trigger fails one step after the switch, so the clean-up is left over. */
    private void moveToUsWithoutCleanUp(Account account, JdbcTemplate shard, String timing, String table) {
        shard.execute("CREATE FUNCTION stop_clean_up() RETURNS trigger LANGUAGE plpgsql AS "
                + "$$ BEGIN RAISE EXCEPTION 'injected failure'; END $$");
        shard.execute("CREATE TRIGGER stop_clean_up " + timing + " ON " + table
                + " FOR EACH ROW EXECUTE FUNCTION stop_clean_up()");
        try {
            assertThat(profile(HttpMethod.PATCH, account, Map.of("countryOfResidence", "US")).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
        } finally {
            shard.execute("DROP TRIGGER stop_clean_up ON " + table);
            shard.execute("DROP FUNCTION stop_clean_up()");
        }
        assertThat(moveState(account)).isEqualTo("SWITCHED");
    }

    private void backdateMove(Account account) {
        accounts.directory.update("UPDATE account_move SET updated_at = now() - interval '2 minutes' WHERE account_id = ?",
                account.id());
    }

    private String moveState(Account account) {
        return accounts.directory.queryForObject("SELECT state FROM account_move WHERE account_id = ?", String.class,
                account.id());
    }

    private static String guard(JdbcTemplate shard, Account account) {
        return shard.queryForObject("SELECT mode FROM shard_account_guard WHERE account_id = ?", String.class,
                account.id());
    }

    private void awaitLockWaits(int expected) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (accounts.shard1.queryForObject("""
                    SELECT count(*)::int FROM pg_stat_activity
                     WHERE datname = current_database() AND wait_event_type = 'Lock'
                    """, Integer.class) >= expected) return;
            Thread.sleep(20);
        }
        throw new AssertionError("Fewer than " + expected + " sessions waited for a lock");
    }

    private JsonNode signIn(Account account) {
        var login = rest.postForEntity("/api/v1/auth/login",
                Map.of("identifier", account.email(), "password", AccountFixtures.PASSWORD), JsonNode.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        return login.getBody();
    }

    private ResponseEntity<JsonNode> session(JsonNode tokens) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(tokens.path("accessToken").asText());
        return rest.exchange("/api/v1/auth/session", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> withRefreshToken(String action, JsonNode tokens) {
        return rest.postForEntity("/api/v1/auth/" + action,
                Map.of("refreshToken", tokens.path("refreshToken").asText()), JsonNode.class);
    }

    private ResponseEntity<JsonNode> profile(HttpMethod method, Account account, Map<String, String> body) {
        var headers = new HttpHeaders();
        headers.set(ProfileController.PROVIDER_HEADER, account.id().toString());
        headers.set("If-Match", "1");
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        return rest.exchange(PROFILE, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private static void assertUnavailable(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().at("/error/retryable").asBoolean()).isTrue();
    }
}
