package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import({AccountFixtures.class, SessionFlowTest.FakeTime.class})
@Testcontainers
class SessionFlowTest {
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
    @Autowired MutableClock clock;
    @Autowired SessionCleanup cleanup;
    @Autowired AccountShardDataSources shardSources;

    @TestConfiguration
    static class FakeTime {
        @Bean
        @Primary
        MutableClock fakeClock() {
            return new MutableClock(Instant.parse("2026-12-22T03:00:00.123456Z"));
        }
    }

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
    void emailAndPhoneSignInIssueEncryptedTokensForTheSameProvider() {
        Account account = accounts.activeAccount(2);
        for (String identifier : List.of(account.email(), account.phone())) {
            var response = login(identifier, AccountFixtures.PASSWORD);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
            Tokens tokens = tokens(response);
            for (String token : List.of(tokens.access(), tokens.refresh())) {
                String[] parts = token.split("\\.", -1);
                assertThat(parts).hasSize(5);
                String header = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
                assertThat(header).contains("\"alg\":\"dir\"", "\"enc\":\"A256GCM\"")
                        .doesNotContain(account.id().toString());
            }

            var session = session(tokens.access());
            assertThat(session.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(session.getBody().path("accountId").asText()).isEqualTo(account.id().toString());
            assertThat(session.getBody().path("role").asText()).isEqualTo("RECEPTIONIST");
        }
        assertThat(count(account, "SELECT count(*) FROM app_session WHERE account_id = ?")).isEqualTo(2);
    }

    @Test
    void unknownWrongAndBlockedSignInsAreIndistinguishable() {
        Account blocked = accounts.activeAccount(1);
        Account wrong = accounts.activeAccount(1);
        for (int attempt = 1; attempt <= 5; attempt++) {
            login(attempt % 2 == 0 ? blocked.phone() : blocked.email(), "Wrong7!");
        }

        var unknownAccount = login("nobody@example.test", AccountFixtures.PASSWORD);
        assertThat(unknownAccount.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(unknownAccount.getBody().at("/error/code").asText()).isEqualTo("SIGN_IN_REJECTED");
        for (var rejected : List.of(login(wrong.email(), "Wrong7!"),
                login(blocked.email(), AccountFixtures.PASSWORD), login(blocked.phone(), "Wrong7!"),
                login("not an identifier", AccountFixtures.PASSWORD))) {
            assertThat(rejected.getStatusCode()).isEqualTo(unknownAccount.getStatusCode());
            assertThat(rejected.getBody()).isEqualTo(unknownAccount.getBody());
            assertThat(withoutDate(rejected)).isEqualTo(withoutDate(unknownAccount));
        }
    }

    @Test
    void blockedAccountSignsInAgainAfterFiveMinutesAndKeepsItsOpenSession() {
        Account account = accounts.activeAccount(1);
        Tokens open = signIn(account);
        for (int attempt = 1; attempt <= 5; attempt++) login(account.email(), "Wrong7!");
        assertThat(login(account.phone(), AccountFixtures.PASSWORD).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(refresh(open.refresh()).getStatusCode()).isEqualTo(HttpStatus.OK);

        clock.advance(Duration.ofMinutes(5));
        assertThat(login(account.phone(), AccountFixtures.PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void accessExpiresAfterFifteenMinutesAndRefreshRenewsIt() {
        Tokens tokens = signIn(accounts.activeAccount(1));
        clock.advance(Duration.ofMinutes(15).minusSeconds(1));
        assertThat(session(tokens.access()).getStatusCode()).isEqualTo(HttpStatus.OK);
        clock.advance(Duration.ofSeconds(1));
        assertInvalidSession(session(tokens.access()));

        Tokens renewed = tokens(refresh(tokens.refresh()));
        assertThat(session(renewed.access()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void refreshReplacesBothCredentialsAndRevokesTheOldAccessToken() throws Exception {
        Tokens first = signIn(accounts.activeAccount(2));
        clock.advance(Duration.ofMinutes(5));
        List<String> before = revocationKeys();
        Tokens second = tokens(refresh(first.refresh()));

        assertThat(second.access()).isNotEqualTo(first.access());
        assertThat(second.refresh()).isNotEqualTo(first.refresh());
        assertInvalidSession(session(first.access()));
        assertThat(session(second.access()).getStatusCode()).isEqualTo(HttpStatus.OK);

        var added = new ArrayList<>(revocationKeys());
        added.removeAll(before);
        assertThat(added).singleElement().asString().startsWith("pp:revoked:access:");
        // The marker lives for the ten minutes the replaced access token had left.
        assertThat(Long.parseLong(redis("TTL", added.getFirst()))).isBetween(570L, 600L);
    }

    @Test
    void reusingARotatedRefreshTokenEndsTheSession() {
        Tokens first = signIn(accounts.activeAccount(1));
        Tokens second = tokens(refresh(first.refresh()));

        assertInvalidSession(refresh(first.refresh()));
        assertInvalidSession(session(second.access()));
        assertInvalidSession(refresh(second.refresh()));
    }

    @Test
    void reuseEndsTheSessionEvenWhenTheRevocationStoreIsDown() {
        Tokens first = signIn(accounts.activeAccount(1));
        Tokens second = tokens(refresh(first.refresh()));
        whileRedisIsPaused(() -> assertInvalidSession(refresh(first.refresh())));

        // The old token is not sent again, so the saved session alone must refuse the copy.
        assertInvalidSession(refresh(second.refresh()));
        assertInvalidSession(session(second.access()));
    }

    @RepeatedTest(5)
    void concurrentUseOfOneRefreshTokenRotatesItOnlyOnce() throws Exception {
        Account account = accounts.activeAccount(2);
        Tokens tokens = signIn(account);
        int requests = 4;
        var ready = new CyclicBarrier(requests);
        var statuses = new ArrayList<HttpStatus>();
        try (var executor = Executors.newFixedThreadPool(requests)) {
            var results = new ArrayList<Future<ResponseEntity<JsonNode>>>();
            for (int request = 0; request < requests; request++) {
                results.add(executor.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return refresh(tokens.refresh());
                }));
            }
            for (var result : results) statuses.add((HttpStatus) result.get(30, TimeUnit.SECONDS).getStatusCode());
        }
        assertThat(statuses).containsOnlyOnce(HttpStatus.OK);
        assertThat(statuses).filteredOn(HttpStatus.UNAUTHORIZED::equals).hasSize(requests - 1);
    }

    @Test
    void refreshDeadlineStaysSevenDaysAfterSignIn() {
        Tokens tokens = signIn(accounts.activeAccount(1));
        clock.advance(Duration.ofDays(6));
        Tokens renewed = tokens(refresh(tokens.refresh()));
        clock.advance(Duration.ofDays(1).minusSeconds(1));
        renewed = tokens(refresh(renewed.refresh()));
        clock.advance(Duration.ofSeconds(1));
        assertInvalidSession(refresh(renewed.refresh()));
    }

    @Test
    void accessIssuedNearTheRefreshDeadlineEndsWithIt() {
        Tokens tokens = signIn(accounts.activeAccount(1));
        clock.advance(Duration.ofDays(7).minusMinutes(1));
        var response = refresh(tokens.refresh());
        assertThat(response.getBody().path("accessExpiresAt")).isEqualTo(response.getBody().path("refreshExpiresAt"));

        Tokens last = tokens(response);
        assertThat(session(last.access()).getStatusCode()).isEqualTo(HttpStatus.OK);
        clock.advance(Duration.ofMinutes(1));
        assertInvalidSession(session(last.access()));
    }

    @Test
    void logoutEndsOnlyThatSessionAndCanBeRepeated() throws Exception {
        Account account = accounts.activeAccount(2);
        Tokens ended = signIn(account);
        Tokens other = signIn(account);
        List<String> before = revocationKeys();

        assertThat(logout(ended.refresh()).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertInvalidSession(session(ended.access()));
        assertInvalidSession(refresh(ended.refresh()));
        assertThat(session(other.access()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(logout(ended.refresh()).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(count(account, "SELECT count(*) FROM app_session WHERE account_id = ? AND revoked_at IS NOT NULL"))
                .isEqualTo(1);

        var added = new ArrayList<>(revocationKeys());
        added.removeAll(before);
        assertThat(added).singleElement().asString().startsWith("pp:revoked:session:");
        assertThat(Long.parseLong(redis("TTL", added.getFirst()))).isBetween(870L, 900L);
    }

    @Test
    void savedLogoutStillAppliesWhenItsRedisMarkerIsLost() throws Exception {
        Tokens tokens = signIn(accounts.activeAccount(1));
        assertThat(logout(tokens.refresh()).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        redis("FLUSHALL");
        assertInvalidSession(session(tokens.access()));
    }

    @Test
    void aReplacedAccessTokenIsRefusedWhenItsRedisMarkerIsLost() throws Exception {
        Tokens first = signIn(accounts.activeAccount(1));
        Tokens second = tokens(refresh(first.refresh()));
        Tokens third = tokens(refresh(second.refresh()));
        redis("FLUSHALL");

        assertInvalidSession(session(first.access()));
        assertInvalidSession(session(second.access()));
        assertThat(session(third.access()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void revocationMarkerAloneRejectsAnAccessToken() throws Exception {
        Account account = accounts.activeAccount(1);
        Tokens tokens = signIn(account);
        UUID sessionId = account.shard().queryForObject("SELECT session_id FROM app_session WHERE account_id = ?",
                UUID.class, account.id());
        redis("SET", "pp:revoked:session:" + sessionId, "1");
        assertInvalidSession(session(tokens.access()));
    }

    @Test
    void revocationStoreOutageReturns503AndLosesNeitherRefreshNorLogout() {
        Account account = accounts.activeAccount(2);
        Tokens refreshing = signIn(account);
        Tokens leaving = signIn(account);
        whileRedisIsPaused(() -> {
            assertUnavailable(session(refreshing.access()));
            assertUnavailable(refresh(refreshing.refresh()));
            assertUnavailable(logout(leaving.refresh()));
            assertThat(login(account.email(), AccountFixtures.PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
        });

        assertInvalidSession(refresh(leaving.refresh()));
        assertThat(logout(leaving.refresh()).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(refresh(refreshing.refresh()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /** Not 503: a missing session is final, so the web app must ask for a new sign-in and not try again. */
    @Test
    void aSessionThatIsNoLongerStoredIsRefused() {
        Account account = accounts.activeAccount(1);
        Tokens tokens = signIn(account);
        account.shard().update("DELETE FROM app_session WHERE account_id = ?", account.id());

        assertInvalidSession(session(tokens.access()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "bearer", "BEARER"})
    void theBearerSchemeIsAcceptedInAnyCase(String scheme) {
        String token = signIn(accounts.activeAccount(1)).access();

        assertThat(sessionWith(scheme + " " + token).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertInvalidSession(sessionWith(scheme + token));
    }

    @Test
    void malformedAndSwappedTokensAreRejected() {
        Tokens tokens = signIn(accounts.activeAccount(1));
        for (String token : List.of("not-a-token", "a.b.c.d.e", tokens.refresh())) assertInvalidSession(session(token));
        for (String token : List.of("not-a-token", tokens.access())) {
            assertInvalidSession(refresh(token));
            assertInvalidSession(logout(token));
        }
        assertInvalidSession(rest.getForEntity("/api/v1/auth/session", JsonNode.class));
        assertThat(session(tokens.access()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"alg\":\"none\"}", "{\"alg\":\"none\",\"enc\":\"A256GCM\"}", "{\"alg\":\"dir\"}", "{\"alg\":\"HS256\"}",
            "{\"alg\":\"dir\",\"enc\":\"A128GCM\"}", "[]", "null", "not json"})
    void unreadableTokenHeadersAreRejectedAsInvalidSessions(String header) {
        String[] parts = signIn(accounts.activeAccount(1)).refresh().split("\\.", -1);
        parts[0] = Base64.getUrlEncoder().withoutPadding().encodeToString(header.getBytes(StandardCharsets.UTF_8));
        String token = String.join(".", parts);
        assertInvalidSession(session(token));
        assertInvalidSession(refresh(token));
        assertInvalidSession(logout(token));
    }

    @Test
    void googleSignInIsUnavailableWithoutItsSettingsWhilePasswordSignInWorks() {
        var start = post("/api/v1/auth/google/start", Map.of());
        assertThat(start.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(start.getBody().at("/error/code").asText()).isEqualTo("GOOGLE_SIGN_IN_UNAVAILABLE");
        assertThat(start.getHeaders().get(HttpHeaders.SET_COOKIE)).isNull();
        assertThat(rest.getForEntity("/api/v1/auth/google/callback?state=a&code=b", JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.COOKIE, "pp_google_sign_in=" + "a".repeat(43));
        assertThat(rest.exchange("/api/v1/auth/google/session", HttpMethod.POST,
                new HttpEntity<>(Map.of("code", "a"), headers), JsonNode.class).getStatusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        signIn(accounts.activeAccount(1));
    }

    @Test
    void unsupportedAcceptHeaderIsRefusedBeforeASessionIsSaved() {
        Account account = accounts.activeAccount(1);
        for (String password : List.of(AccountFixtures.PASSWORD, "Wrong7!")) {
            var headers = new HttpHeaders();
            headers.setAccept(List.of(MediaType.APPLICATION_XML));
            var body = Map.of("identifier", account.email(), "password", password);
            var response = rest.exchange("/api/v1/auth/login", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_ACCEPTABLE);
        }
        assertThat(count(account, "SELECT count(*) FROM app_session WHERE account_id = ?")).isZero();
    }

    @Test
    void missingFieldsReturnFieldErrors() {
        var response = post("/api/v1/auth/login", Map.of("identifier", " "));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().at("/error/fieldErrors").findValuesAsText("field"))
                .containsExactly("identifier", "password");
        for (String action : List.of("refresh", "logout")) {
            response = post("/api/v1/auth/" + action, Map.of());
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(response.getBody().at("/error/fieldErrors").findValuesAsText("field"))
                    .containsExactly("refreshToken");
        }
    }

    @Test
    void anAccountBeingMovedKeepsItsSessionButCannotChangeIt() {
        Account account = accounts.activeAccount(1);
        Tokens tokens = signIn(account);
        account.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", account.id());
        assertThat(session(tokens.access()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertUnavailable(logout(tokens.refresh()));
        assertUnavailable(refresh(tokens.refresh()));
        account.shard().update("UPDATE shard_account_guard SET mode = 'SERVING' WHERE account_id = ?", account.id());
        assertThat(refresh(tokens.refresh()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void placementReadJustBeforeAMoveEndsDoesNotEndTheSession() {
        Account account = accounts.activeAccount(2);
        Tokens tokens = signIn(account);
        accounts.recordShard(account, 1);
        assertUnavailable(session(tokens.access()));
        assertUnavailable(refresh(tokens.refresh()));
        assertThat(logout(tokens.refresh()).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        accounts.recordShard(account, 2);
        assertThat(refresh(tokens.refresh()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void oldSessionsAndFailuresAreDeletedOnBothShardsAfterThirtyDays() {
        var old = List.of(accounts.activeAccount(1), accounts.activeAccount(2));
        for (Account account : old) {
            signIn(account);
            logout(signIn(account).refresh());
            login(account.email(), "Wrong7!");
        }

        clock.advance(Duration.ofDays(30).minusMinutes(1));
        cleanup.deleteOldRows();
        for (Account account : old) assertThat(failures(account)).isEqualTo(1);
        clock.advance(Duration.ofMinutes(2));
        cleanup.deleteOldRows();
        for (Account account : old) assertThat(failures(account)).isZero();

        // A session's 30 days start at its refresh deadline, seven days after sign-in.
        signIn(old.getFirst());
        clock.advance(Duration.ofDays(7).minusMinutes(2));
        cleanup.deleteOldRows();
        assertThat(sessions(old.getFirst())).isEqualTo(3);
        assertThat(sessions(old.getLast())).isEqualTo(2);
        clock.advance(Duration.ofMinutes(2));
        cleanup.deleteOldRows();
        assertThat(sessions(old.getFirst())).isEqualTo(1); // the new one
        assertThat(sessions(old.getLast())).isZero();
    }

    @Test
    void oneCleanupDeletesMoreThanOneBatch() {
        Account account = accounts.activeAccount(1);
        account.shard().update("""
                INSERT INTO failed_login (failure_id, account_id, failed_at)
                SELECT gen_random_uuid(), ?, ? FROM generate_series(1, ?)
                """, account.id(), Timestamp.from(clock.instant().minus(Duration.ofDays(31))), SessionCleanup.BATCH + 1);

        cleanup.deleteOldRows();

        assertThat(failures(account)).isZero();
    }

    @Test
    void aShardThatIsDownDoesNotStopTheCleanupOfTheOther() {
        Account account = accounts.activeAccount(2);
        account.shard().update("INSERT INTO failed_login (failure_id, account_id, failed_at) VALUES (?, ?, ?)",
                UUID.randomUUID(), account.id(), Timestamp.from(clock.instant().minus(Duration.ofDays(31))));
        var stores = new LinkedHashMap<String, DataSource>();
        stores.put("shard-1", new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/down"));
        stores.put("shard-2", shardSources.byDestination().get("shard-2"));

        new SessionCleanup(new AccountShardDataSources(stores), clock).deleteOldRows();

        assertThat(failures(account)).isZero();
    }

    /** Another copy of the service may be deleting the same rows. */
    @Test
    void theCleanupSkipsRowsThatSomeoneElseHolds() throws Exception {
        Account account = accounts.activeAccount(1);
        for (int i = 0; i < 3; i++) login(account.email(), "Wrong7!");
        clock.advance(Duration.ofDays(31));
        try (var other = account.shard().getDataSource().getConnection()) {
            other.setAutoCommit(false);
            try (var lock = other.prepareStatement("SELECT 1 FROM failed_login WHERE account_id = ? LIMIT 1 FOR UPDATE")) {
                lock.setObject(1, account.id());
                lock.executeQuery().close();
            }
            cleanup.deleteOldRows();
            assertThat(failures(account)).isEqualTo(1);
            other.rollback();
        }
    }

    private static long sessions(Account account) {
        return count(account, "SELECT count(*) FROM app_session WHERE account_id = ?");
    }

    private static long failures(Account account) {
        return count(account, "SELECT count(*) FROM failed_login WHERE account_id = ?");
    }

    private static void whileRedisIsPaused(Runnable checks) {
        var docker = REDIS.getDockerClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            checks.run();
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
    }

    private record Tokens(String access, String refresh) {}

    private Tokens signIn(Account account) {
        return tokens(login(account.email(), AccountFixtures.PASSWORD));
    }

    private static Tokens tokens(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return new Tokens(response.getBody().path("accessToken").asText(),
                response.getBody().path("refreshToken").asText());
    }

    private ResponseEntity<JsonNode> login(String identifier, String password) {
        return post("/api/v1/auth/login", Map.of("identifier", identifier, "password", password));
    }

    private ResponseEntity<JsonNode> refresh(String token) {
        return post("/api/v1/auth/refresh", Map.of("refreshToken", token));
    }

    private ResponseEntity<JsonNode> logout(String token) {
        return post("/api/v1/auth/logout", Map.of("refreshToken", token));
    }

    private ResponseEntity<JsonNode> session(String accessToken) {
        return sessionWith("Bearer " + accessToken);
    }

    private ResponseEntity<JsonNode> sessionWith(String authorization) {
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, authorization);
        return rest.exchange("/api/v1/auth/session", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(String path, Map<String, String> body) {
        return rest.postForEntity(path, body, JsonNode.class);
    }

    private static void assertInvalidSession(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo("INVALID_SESSION");
    }

    private static void assertUnavailable(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(response.getBody().at("/error/retryable").asBoolean()).isTrue();
    }

    private static HttpHeaders withoutDate(ResponseEntity<?> response) {
        var headers = new HttpHeaders();
        headers.putAll(response.getHeaders());
        headers.remove(HttpHeaders.DATE);
        return headers;
    }

    private static long count(Account account, String sql) {
        return account.shard().queryForObject(sql, Long.class, account.id());
    }

    private static List<String> revocationKeys() throws Exception {
        return redis("KEYS", "pp:revoked:*").lines().filter(line -> !line.isBlank()).toList();
    }

    private static String redis(String... command) throws Exception {
        var args = new ArrayList<>(List.of("redis-cli", "--no-auth-warning", "-a", "revocation-test"));
        args.addAll(List.of(command));
        return REDIS.execInContainer(args.toArray(String[]::new)).getStdout().strip();
    }
}
