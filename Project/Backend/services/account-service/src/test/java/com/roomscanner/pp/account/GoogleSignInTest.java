package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import({AccountFixtures.class, GoogleSignInTest.FakeTime.class})
@Testcontainers
class GoogleSignInTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private static final Instant START = Instant.parse("2026-12-25T03:00:00Z");
    private static final String ACCESS_KEY = TestKeys.random();
    private static final String REFRESH_KEY = TestKeys.random();
    private static final FakeGoogle GOOGLE = new FakeGoogle();
    private static final String RESULT_PAGE = "http://localhost:5173/sign-in/google#";

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;
    @Autowired MutableClock clock;
    @Autowired Environment environment;

    @TestConfiguration
    static class FakeTime {
        @Bean
        @Primary
        MutableClock fakeClock() {
            return new MutableClock(START);
        }
    }

    @DynamicPropertySource
    static void stores(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        registry.add("account.session.access-key", () -> ACCESS_KEY);
        registry.add("account.session.refresh-key", () -> REFRESH_KEY);
        registry.add("account.session.revocation-redis.host", REDIS::getHost);
        registry.add("account.session.revocation-redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("account.google.client-id", () -> FakeGoogle.CLIENT_ID);
        registry.add("account.google.client-secret", () -> FakeGoogle.CLIENT_SECRET);
        registry.add("account.google.callback-url", () -> FakeGoogle.CALLBACK);
        registry.add("account.google.token-url", () -> GOOGLE.url("/token"));
        registry.add("account.google.keys-url", () -> GOOGLE.url("/certs"));
    }

    @AfterAll
    static void stopGoogle() {
        GOOGLE.close();
    }

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @Test
    void startAsksGoogleOnlyForOpenidAndEmailAndBindsTheBrowser() {
        var response = start();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");

        String url = response.getBody().path("authorizationUrl").asText();
        assertThat(url).startsWith("https://accounts.google.com/o/oauth2/v2/auth?");
        assertThat(FakeGoogle.parameter(url, "scope")).isEqualTo("openid email");
        assertThat(FakeGoogle.parameter(url, "response_type")).isEqualTo("code");
        assertThat(FakeGoogle.parameter(url, "client_id")).isEqualTo(FakeGoogle.CLIENT_ID);
        assertThat(FakeGoogle.parameter(url, "redirect_uri")).isEqualTo(FakeGoogle.CALLBACK);
        assertThat(FakeGoogle.parameter(url, "code_challenge_method")).isEqualTo("S256");
        assertThat(url).doesNotContain(FakeGoogle.CLIENT_SECRET);

        String setCookie = response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        assertThat(setCookie).contains("HttpOnly", "SameSite=Lax", "Path=/api/v1/auth/google", "Max-Age=600");
        // The cookie proves which browser started, so its value must not travel to Google.
        assertThat(url).doesNotContain(cookie(response).substring(cookie(response).indexOf('=') + 1));
    }

    @Test
    void returningUserGetsAnSsoSessionOnTheRecordedShard() throws Exception {
        for (int shard : List.of(1, 2)) {
            String subject = subject();
            Account account = accounts.googleAccount(shard, subject);
            Attempt attempt = attempt();
            // Google may report another email later. The account is still found by its subject.
            var callback = callback(attempt, approve(attempt, subject, "new-address@example.test"));
            assertThat(callback.getStatusCode()).isEqualTo(HttpStatus.FOUND);
            assertThat(callback.getHeaders().getCacheControl()).isEqualTo("no-store");

            var issued = exchange(attempt, code(callback));
            assertThat(issued.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(issued.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(issued.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
            String access = issued.getBody().path("accessToken").asText();
            assertThat(session(access).getBody().path("accountId").asText()).isEqualTo(account.id().toString());
            assertThat(account.shard().queryForList("SELECT auth_method FROM app_session WHERE account_id = ?",
                    String.class, account.id())).containsExactly("SSO");

            // Neither token may appear in an address, where history and logs would keep it.
            assertThat(callback.getHeaders().getLocation().toString())
                    .doesNotContain(access, issued.getBody().path("refreshToken").asText());
        }
    }

    @Test
    void accessTokenCarriesBothIdentitiesAndTheRoleBeforeAndAfterARefresh() throws Exception {
        String subject = subject();
        Account account = accounts.googleAccount(2, subject);
        JsonNode first = signIn(subject);
        assertBothIdentities(first, account, subject);

        JsonNode second = post("/api/v1/auth/refresh", Map.of("refreshToken", first.path("refreshToken").asText()), null).getBody();
        assertBothIdentities(second, account, subject);
        assertThat(session(first.path("accessToken").asText()).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void googleSessionExpiresAndEndsLikeAPasswordSession() {
        String subject = subject();
        accounts.googleAccount(1, subject);
        JsonNode tokens = signIn(subject);
        clock.advance(Duration.ofMinutes(15));
        assertThat(session(tokens.path("accessToken").asText()).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var refresh = Map.of("refreshToken", tokens.path("refreshToken").asText());
        var renewed = post("/api/v1/auth/refresh", refresh, null);
        assertThat(renewed.getStatusCode()).isEqualTo(HttpStatus.OK);
        var latest = Map.of("refreshToken", renewed.getBody().path("refreshToken").asText());
        assertThat(post("/api/v1/auth/logout", latest, null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(session(renewed.getBody().path("accessToken").asText()).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(post("/api/v1/auth/refresh", latest, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    enum BadToken {
        WRONG_AUDIENCE(claims -> claims.audience("another-client.apps.googleusercontent.com")),
        WRONG_ISSUER(claims -> claims.issuer("https://accounts.example.test")),
        EXPIRED(claims -> claims.expirationTime(Date.from(START.minus(Duration.ofDays(1))))),
        WRONG_NONCE(claims -> claims.claim("nonce", "another-browser")),
        MISSING_NONCE(claims -> claims.claim("nonce", null)),
        MISSING_SUBJECT(claims -> claims.subject(null)),
        FOREIGN_SIGNATURE(claims -> claims);

        private final UnaryOperator<JWTClaimsSet.Builder> change;

        BadToken(UnaryOperator<JWTClaimsSet.Builder> change) {
            this.change = change;
        }
    }

    @ParameterizedTest
    @EnumSource(BadToken.class)
    void invalidGoogleTokenCreatesNothing(BadToken bad) {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        long before = accountsAndCodes();
        Attempt attempt = attempt();
        String code;
        if (bad == BadToken.FOREIGN_SIGNATURE) {
            // Same key ID as Google's, so only the signature itself gives it away.
            code = GOOGLE.approve(attempt.url(), new JWTClaimsSet.Builder().issuer(FakeGoogle.ISSUER)
                    .audience(FakeGoogle.CLIENT_ID).subject(subject).claim("nonce", FakeGoogle.parameter(attempt.url(), "nonce"))
                    .expirationTime(Date.from(clock.instant().plusSeconds(3600))).build(), FakeGoogle.rsaKey("google-key"));
        } else {
            code = GOOGLE.approve(attempt.url(), subject, account.email(), clock.instant(), bad.change);
        }

        assertRefused(callback(attempt, code), "GOOGLE_SIGN_IN_FAILED");
        assertThat(accountsAndCodes()).isEqualTo(before);
        assertThat(sessions(account)).isZero();
    }

    @Test
    void googlesShortIssuerNameIsTheSameIssuer() {
        String subject = subject();
        accounts.googleAccount(1, subject);
        Attempt attempt = attempt();
        String code = GOOGLE.approve(attempt.url(), subject, "a@example.test", clock.instant(),
                claims -> claims.issuer("accounts.google.com"));
        assertThat(exchange(attempt, code(callback(attempt, code))).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void callbackFromAnotherBrowserIsRefusedAndLeavesTheAttemptUsable() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt started = attempt();
        Attempt other = attempt();
        String code = approve(started, subject, account.email());

        for (String cookie : new String[] {null, other.cookie(), "pp_google_sign_in=", "pp_google_sign_in=forged"}) {
            var refused = callback(new Attempt(started.url(), cookie), code);
            assertRefused(refused, "GOOGLE_SIGN_IN_EXPIRED");
            // Anyone can send a browser to the callback, so a wrong one must not end that browser's own attempt.
            assertThat(refused.getHeaders().get(HttpHeaders.SET_COOKIE)).isNull();
        }
        assertThat(sessions(account)).isZero();
        assertThat(exchange(started, code(callback(started, code))).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void cancelAtGoogleCreatesNothing() {
        long before = accountsAndCodes();
        Attempt attempt = attempt();
        var response = get("/api/v1/auth/google/callback?error=access_denied&state="
                + FakeGoogle.parameter(attempt.url(), "state"), attempt.cookie());
        assertRefused(response, "GOOGLE_SIGN_IN_CANCELLED");
        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
        assertThat(accountsAndCodes()).isEqualTo(before);
    }

    @Test
    void callbackCannotBeRepeated() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt attempt = attempt();
        String googleCode = approve(attempt, subject, account.email());
        code(callback(attempt, googleCode));
        assertRefused(callback(attempt, googleCode), "GOOGLE_SIGN_IN_EXPIRED");
    }

    @Test
    void codeWorksOnceOnlyInItsBrowserAndOnlyForAMinute() {
        String subject = subject();
        Account account = accounts.googleAccount(2, subject);
        Attempt attempt = attempt();
        String code = code(callback(attempt, approve(attempt, subject, account.email())));

        assertExpired(exchange(new Attempt(attempt.url(), null), code));
        assertExpired(exchange(attempt(), code));
        assertExpired(exchange(attempt, "not-the-code"));
        assertThat(exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertExpired(exchange(attempt, code));

        Attempt slow = attempt();
        String late = code(callback(slow, approve(slow, subject, account.email())));
        clock.advance(Duration.ofMinutes(1));
        assertExpired(exchange(slow, late));
        assertThat(sessions(account)).isEqualTo(1);
    }

    @Test
    void concurrentUseOfOneCodeCreatesOneSession() throws Exception {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt attempt = attempt();
        String code = code(callback(attempt, approve(attempt, subject, account.email())));
        int requests = 4;
        var ready = new CyclicBarrier(requests);
        var statuses = new ArrayList<HttpStatus>();
        try (var executor = Executors.newFixedThreadPool(requests)) {
            var results = new ArrayList<Future<ResponseEntity<JsonNode>>>();
            for (int request = 0; request < requests; request++) {
                results.add(executor.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return exchange(attempt, code);
                }));
            }
            for (var result : results) statuses.add((HttpStatus) result.get(30, TimeUnit.SECONDS).getStatusCode());
        }
        assertThat(statuses).containsOnlyOnce(HttpStatus.OK);
        assertThat(statuses).filteredOn(HttpStatus.UNAUTHORIZED::equals).hasSize(requests - 1);
        assertThat(sessions(account)).isEqualTo(1);
    }

    @Test
    void sameEmailDoesNotOpenAnotherPersonsAccount() {
        Account local = accounts.activeAccount(1);
        Attempt attempt = attempt();
        var refused = exchange(attempt, code(callback(attempt, approve(attempt, subject(), local.email()))));
        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(refused.getBody().at("/error/code").asText()).isEqualTo("GOOGLE_ACCOUNT_NOT_FOUND");
        assertThat(sessions(local)).isZero();
    }

    @Test
    void unfinishedRegistrationGetsNoSession() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        accounts.directory.update("UPDATE account_placement SET status = 'RESERVED' WHERE account_id = ?", account.id());
        Attempt attempt = attempt();
        var refused = exchange(attempt, code(callback(attempt, approve(attempt, subject, account.email()))));
        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(sessions(account)).isZero();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            503 | {}
            401 | {"error":"invalid_client"}
            400 | {"error":"redirect_uri_mismatch"}
            400 | not json
            200 | {"access_token":"no ID token"}
            """)
    void googleOutageOrWrongSettingsReturnToTheWebAppAsUnavailable(int status, String body) {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt attempt = attempt();
        String googleCode = approve(attempt, subject, account.email());
        GOOGLE.failWith(status, body);
        try {
            assertRefused(callback(attempt, googleCode), "GOOGLE_SIGN_IN_UNAVAILABLE");
        } finally {
            GOOGLE.recover();
        }
        assertThat(sessions(account)).isZero();
    }

    @Test
    void codeSurvivesAnAccountMoveInProgress() {
        String subject = subject();
        Account account = accounts.googleAccount(2, subject);
        Attempt attempt = attempt();
        String code = code(callback(attempt, approve(attempt, subject, account.email())));

        account.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", account.id());
        assertThat(exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        account.shard().update("UPDATE shard_account_guard SET mode = 'SERVING' WHERE account_id = ?", account.id());
        assertThat(exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void eachStepCanReachADifferentCopyOfTheService() {
        String subject = subject();
        accounts.googleAccount(1, subject);
        var settings = new ArrayList<String>(List.of("--server.port=0", "--eureka.client.enabled=false"));
        for (String name : List.of("account.session.access-key", "account.session.refresh-key",
                "account.session.revocation-redis.host", "account.session.revocation-redis.port",
                "account.google.client-id", "account.google.client-secret", "account.google.callback-url",
                "account.google.token-url", "account.google.keys-url")) {
            settings.add("--" + name + "=" + environment.getProperty(name));
        }
        for (String database : List.of("directory", "shard1", "shard2")) {
            for (String setting : List.of("url", "username", "password")) {
                String name = "account.database." + database + "." + setting;
                settings.add("--" + name + "=" + environment.getProperty(name));
            }
        }
        try (var copy = new SpringApplicationBuilder(AccountServiceApplication.class, FakeTime.class)
                .run(settings.toArray(String[]::new))) {
            String other = "http://localhost:" + copy.getEnvironment().getProperty("local.server.port");
            copy.getBean(MutableClock.class).advance(Duration.between(START, clock.instant()));

            Attempt attempt = attempt();
            var callback = get(other + "/api/v1/auth/google/callback?state=" + FakeGoogle.parameter(attempt.url(), "state")
                    + "&code=" + approve(attempt, subject, "a@example.test"), attempt.cookie());
            assertThat(exchange(attempt, code(callback)).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
    }

    @Test
    void missingCodeReturnsAFieldError() {
        var response = post("/api/v1/auth/google/session", Map.of(), attempt().cookie());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().at("/error/fieldErrors").findValuesAsText("field")).containsExactly("code");
    }

    /** One browser that has started: the address it is sent to and the cookie it holds. */
    private record Attempt(String url, String cookie) {}

    private Attempt attempt() {
        var response = start();
        return new Attempt(response.getBody().path("authorizationUrl").asText(), cookie(response));
    }

    private JsonNode signIn(String subject) {
        Attempt attempt = attempt();
        var issued = exchange(attempt, code(callback(attempt, approve(attempt, subject, "a@example.test"))));
        assertThat(issued.getStatusCode()).isEqualTo(HttpStatus.OK);
        return issued.getBody();
    }

    private String approve(Attempt attempt, String subject, String email) {
        return GOOGLE.approve(attempt.url(), subject, email, clock.instant(), claims -> claims);
    }

    private ResponseEntity<JsonNode> start() {
        return post("/api/v1/auth/google/start", Map.of(), null);
    }

    private ResponseEntity<JsonNode> callback(Attempt attempt, String googleCode) {
        return get("/api/v1/auth/google/callback?state=" + FakeGoogle.parameter(attempt.url(), "state")
                + "&code=" + googleCode + "&scope=email%20openid&authuser=0&prompt=none", attempt.cookie());
    }

    private ResponseEntity<JsonNode> exchange(Attempt attempt, String code) {
        return post("/api/v1/auth/google/session", Map.of("code", code), attempt.cookie());
    }

    private ResponseEntity<JsonNode> session(String accessToken) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        return rest.exchange("/api/v1/auth/session", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(String url, String cookie) {
        return rest.exchange(URI.create(url), HttpMethod.GET, new HttpEntity<>(headers(cookie)), JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(String path, Map<String, String> body, String cookie) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers(cookie)), JsonNode.class);
    }

    private static HttpHeaders headers(String cookie) {
        var headers = new HttpHeaders();
        if (cookie != null) headers.set(HttpHeaders.COOKIE, cookie);
        return headers;
    }

    private static String cookie(ResponseEntity<?> response) {
        return response.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0];
    }

    private static String code(ResponseEntity<?> callback) {
        assertThat(callback.getHeaders().getLocation()).asString().startsWith(RESULT_PAGE + "code=");
        return callback.getHeaders().getLocation().toString().substring((RESULT_PAGE + "code=").length());
    }

    private static void assertRefused(ResponseEntity<?> callback, String error) {
        assertThat(callback.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(callback.getHeaders().getLocation()).asString().isEqualTo(RESULT_PAGE + "error=" + error);
    }

    private static void assertExpired(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody().at("/error/code").asText()).isEqualTo("GOOGLE_SIGN_IN_EXPIRED");
    }

    private static void assertBothIdentities(JsonNode tokens, Account account, String subject) throws Exception {
        EncryptedJWT token = EncryptedJWT.parse(tokens.path("accessToken").asText());
        String header = new String(Base64.getUrlDecoder().decode(token.serialize().split("\\.")[0]), StandardCharsets.UTF_8);
        assertThat(header).doesNotContain(subject);
        token.decrypt(new DirectDecrypter(Base64.getDecoder().decode(ACCESS_KEY)));
        assertThat(token.getJWTClaimsSet().getClaims())
                .containsEntry("iss", "pp-account-service")
                .containsEntry("sub", account.id().toString())
                .containsEntry("role", "RECEPTIONIST")
                .containsEntry("idp_iss", FakeGoogle.ISSUER)
                .containsEntry("idp_sub", subject);
    }

    private long accountsAndCodes() {
        return accounts.directory.queryForObject("""
                SELECT (SELECT count(*) FROM account_placement) + (SELECT count(*) FROM registration_attempt)
                     + (SELECT count(*) FROM sso_sign_in_code)
                """, Long.class);
    }

    private static long sessions(Account account) {
        return account.shard().queryForObject("SELECT count(*) FROM app_session WHERE account_id = ?", Long.class,
                account.id());
    }

    private static String subject() {
        return "google-" + UUID.randomUUID();
    }
}
