package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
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
import com.roomscanner.pp.account.GoogleBrowser.Attempt;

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

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;
    @Autowired MutableClock clock;
    @Autowired Environment environment;
    private GoogleBrowser browser;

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
    void openBrowser() {
        browser = new GoogleBrowser(rest, GOOGLE, clock);
    }

    @Test
    void startAsksGoogleOnlyForOpenidAndEmailAndBindsTheBrowser() {
        var response = browser.start();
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
        assertThat(url).doesNotContain(GoogleBrowser.cookie(response).substring(GoogleBrowser.cookie(response).indexOf('=') + 1));
    }

    @Test
    void returningUserGetsAnSsoSessionOnTheRecordedShard() throws Exception {
        for (int shard : List.of(1, 2)) {
            String subject = subject();
            Account account = accounts.googleAccount(shard, subject);
            Attempt attempt = browser.attempt();
            // Google may report another email later. The account is still found by its subject.
            var callback = browser.callback(attempt, browser.approve(attempt, subject, "new-address@example.test"));
            assertThat(callback.getStatusCode()).isEqualTo(HttpStatus.FOUND);
            assertThat(callback.getHeaders().getCacheControl()).isEqualTo("no-store");

            var issued = browser.exchange(attempt, GoogleBrowser.code(callback));
            assertThat(issued.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(issued.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(issued.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
            String access = issued.getBody().path("accessToken").asText();
            assertThat(browser.session(access).getBody().path("accountId").asText()).isEqualTo(account.id().toString());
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

        JsonNode second = browser.post("/api/v1/auth/refresh", Map.of("refreshToken", first.path("refreshToken").asText()), null).getBody();
        assertBothIdentities(second, account, subject);
        assertThat(browser.session(first.path("accessToken").asText()).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void googleSessionExpiresAndEndsLikeAPasswordSession() {
        String subject = subject();
        accounts.googleAccount(1, subject);
        JsonNode tokens = signIn(subject);
        clock.advance(Duration.ofMinutes(15));
        assertThat(browser.session(tokens.path("accessToken").asText()).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var refresh = Map.of("refreshToken", tokens.path("refreshToken").asText());
        var renewed = browser.post("/api/v1/auth/refresh", refresh, null);
        assertThat(renewed.getStatusCode()).isEqualTo(HttpStatus.OK);
        var latest = Map.of("refreshToken", renewed.getBody().path("refreshToken").asText());
        assertThat(browser.post("/api/v1/auth/logout", latest, null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(browser.session(renewed.getBody().path("accessToken").asText()).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(browser.post("/api/v1/auth/refresh", latest, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    enum BadToken {
        WRONG_AUDIENCE(claims -> claims.audience("another-client.apps.googleusercontent.com")),
        WRONG_ISSUER(claims -> claims.issuer("https://accounts.example.test")),
        EXPIRED(claims -> claims.expirationTime(Date.from(START.minus(Duration.ofDays(1))))),
        WRONG_NONCE(claims -> claims.claim("nonce", "another-browser")),
        MISSING_NONCE(claims -> claims.claim("nonce", null)),
        MISSING_SUBJECT(claims -> claims.subject(null)),
        BLANK_SUBJECT(claims -> claims.subject(" ")),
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
        Attempt attempt = browser.attempt();
        String code;
        if (bad == BadToken.FOREIGN_SIGNATURE) {
            // Same key ID as Google's, so only the signature itself gives it away.
            code = GOOGLE.approve(attempt.url(), new JWTClaimsSet.Builder().issuer(FakeGoogle.ISSUER)
                    .audience(FakeGoogle.CLIENT_ID).subject(subject).claim("nonce", FakeGoogle.parameter(attempt.url(), "nonce"))
                    .expirationTime(Date.from(clock.instant().plusSeconds(3600))).build(), FakeGoogle.rsaKey("google-key"));
        } else {
            code = GOOGLE.approve(attempt.url(), subject, account.email(), clock.instant(), bad.change);
        }

        assertRefused(browser.callback(attempt, code), "GOOGLE_SIGN_IN_FAILED");
        assertThat(accountsAndCodes()).isEqualTo(before);
        assertThat(sessions(account)).isZero();
    }

    @Test
    void googlesShortIssuerNameIsTheSameIssuer() {
        String subject = subject();
        accounts.googleAccount(1, subject);
        Attempt attempt = browser.attempt();
        String code = GOOGLE.approve(attempt.url(), subject, "a@example.test", clock.instant(),
                claims -> claims.issuer("accounts.google.com"));
        assertThat(browser.exchange(attempt, GoogleBrowser.code(browser.callback(attempt, code))).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void callbackFromAnotherBrowserIsRefusedAndLeavesTheAttemptUsable() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt started = browser.attempt();
        Attempt other = browser.attempt();
        String code = browser.approve(started, subject, account.email());

        for (String cookie : new String[] {null, other.cookie(), "pp_google_sign_in=", "pp_google_sign_in=forged"}) {
            var refused = browser.callback(new Attempt(started.url(), cookie), code);
            assertRefused(refused, "GOOGLE_SIGN_IN_EXPIRED");
            // Anyone can send a browser to the callback, so a wrong one must not end that browser's own attempt.
            assertThat(refused.getHeaders().get(HttpHeaders.SET_COOKIE)).isNull();
        }
        assertThat(sessions(account)).isZero();
        assertThat(browser.exchange(started, GoogleBrowser.code(browser.callback(started, code))).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void cancelAtGoogleCreatesNothing() {
        long before = accountsAndCodes();
        Attempt attempt = browser.attempt();
        var response = browser.get("/api/v1/auth/google/callback?error=access_denied&state="
                + FakeGoogle.parameter(attempt.url(), "state"), attempt.cookie());
        assertRefused(response, "GOOGLE_SIGN_IN_CANCELLED");
        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
        assertThat(accountsAndCodes()).isEqualTo(before);
    }

    @Test
    void callbackWithAnotherErrorOrWithoutACodeIsAFailedSignIn() {
        for (String answer : List.of("&error=server_error", "&error=&code=a", "")) {
            Attempt attempt = browser.attempt();
            assertRefused(browser.get("/api/v1/auth/google/callback?state="
                    + FakeGoogle.parameter(attempt.url(), "state") + answer, attempt.cookie()), "GOOGLE_SIGN_IN_FAILED");
        }
    }

    @Test
    void databaseFailureDuringTheCallbackReturnsToTheWebApp() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt attempt = browser.attempt();
        String googleCode = browser.approve(attempt, subject, account.email());
        accounts.directory.execute("ALTER TABLE sso_sign_in_code RENAME TO test_unavailable_code");
        try {
            assertRefused(browser.callback(attempt, googleCode), "GOOGLE_SIGN_IN_UNAVAILABLE");
        } finally {
            accounts.directory.execute("ALTER TABLE test_unavailable_code RENAME TO sso_sign_in_code");
        }
        assertThat(browser.signIn(subject, account.email()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void returningUserNeedsNoVerifiedEmailAndOpensNoRegistration() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt attempt = browser.attempt();
        String googleCode = GOOGLE.approve(attempt.url(), subject, "new-address@example.test", clock.instant(),
                claims -> claims.claim("email_verified", false));
        assertThat(browser.exchange(attempt, GoogleBrowser.code(browser.callback(attempt, googleCode))).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(sessions(account)).isEqualTo(1);
        assertThat(accounts.directory.queryForList("SELECT status FROM registration_attempt WHERE sso_subject = ?",
                String.class, subject)).containsExactly("COMPLETE");
    }

    @Test
    void googleIdentityNeverOpensAPasswordAccount() {
        String subject = subject();
        Account local = accounts.activeAccount(1);
        accounts.directory.update("INSERT INTO sso_identity (issuer, subject, account_id) VALUES (?, ?, ?)",
                FakeGoogle.ISSUER, subject, local.id());
        assertExpired(browser.signIn(subject, local.email()));
        assertThat(sessions(local)).isZero();
    }

    @Test
    void expiredCodesAreDeletedByTheNextSignIn() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        String unused = "SELECT count(*) FROM sso_sign_in_code WHERE subject = ?";
        for (int i = 0; i < 2; i++) {
            Attempt attempt = browser.attempt();
            GoogleBrowser.code(browser.callback(attempt, browser.approve(attempt, subject, account.email())));
        }
        assertThat(accounts.directory.queryForObject(unused, Long.class, subject)).isEqualTo(2);
        clock.advance(GoogleSignInService.CODE_LIFETIME);
        signIn(subject);
        assertThat(accounts.directory.queryForObject(unused, Long.class, subject)).isZero();
    }

    @Test
    void callbackCannotBeRepeated() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt attempt = browser.attempt();
        String googleCode = browser.approve(attempt, subject, account.email());
        GoogleBrowser.code(browser.callback(attempt, googleCode));
        assertRefused(browser.callback(attempt, googleCode), "GOOGLE_SIGN_IN_EXPIRED");
    }

    @Test
    void codeWorksOnceOnlyInItsBrowserAndOnlyForAMinute() {
        String subject = subject();
        Account account = accounts.googleAccount(2, subject);
        Attempt attempt = browser.attempt();
        String code = GoogleBrowser.code(browser.callback(attempt, browser.approve(attempt, subject, account.email())));

        assertExpired(browser.exchange(new Attempt(attempt.url(), null), code));
        assertExpired(browser.exchange(browser.attempt(), code));
        assertExpired(browser.exchange(attempt, "not-the-code"));
        assertThat(browser.exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertExpired(browser.exchange(attempt, code));

        Attempt slow = browser.attempt();
        String late = GoogleBrowser.code(browser.callback(slow, browser.approve(slow, subject, account.email())));
        clock.advance(Duration.ofMinutes(1));
        assertExpired(browser.exchange(slow, late));
        assertThat(sessions(account)).isEqualTo(1);
    }

    @Test
    void concurrentUseOfOneCodeCreatesOneSession() throws Exception {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt attempt = browser.attempt();
        String code = GoogleBrowser.code(browser.callback(attempt, browser.approve(attempt, subject, account.email())));
        int requests = 4;
        var ready = new CyclicBarrier(requests);
        var statuses = new ArrayList<HttpStatus>();
        try (var executor = Executors.newFixedThreadPool(requests)) {
            var results = new ArrayList<Future<ResponseEntity<JsonNode>>>();
            for (int request = 0; request < requests; request++) {
                results.add(executor.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return browser.exchange(attempt, code);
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
        assertThat(browser.signIn(subject(), local.email()).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(sessions(local)).isZero();
    }

    @Test
    void unfinishedRegistrationGetsNoSession() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        accounts.directory.update("UPDATE account_placement SET status = 'RESERVED' WHERE account_id = ?", account.id());
        // The unfinished registration still holds the email.
        assertThat(browser.signIn(subject, account.email()).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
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
        Attempt attempt = browser.attempt();
        String googleCode = browser.approve(attempt, subject, account.email());
        GOOGLE.failWith(status, body);
        try {
            assertRefused(browser.callback(attempt, googleCode), "GOOGLE_SIGN_IN_UNAVAILABLE");
        } finally {
            GOOGLE.recover();
        }
        assertThat(sessions(account)).isZero();
    }

    @Test
    void slowGoogleReturnsToTheWebAppAsUnavailable() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        Attempt attempt = browser.attempt();
        String googleCode = browser.approve(attempt, subject, account.email());
        GOOGLE.answerAfter(Duration.ofSeconds(8));
        try {
            assertRefused(browser.callback(attempt, googleCode), "GOOGLE_SIGN_IN_UNAVAILABLE");
        } finally {
            GOOGLE.recover();
        }
        assertThat(sessions(account)).isZero();
    }

    @Test
    void blockedShardDoesNotStopSignInOnTheOtherShard() throws Exception {
        Account other = accounts.activeAccount(1);
        int waiting = 10; // As many as the directory has connections.
        var attempts = new ArrayList<Attempt>();
        var codes = new ArrayList<String>();
        for (int i = 0; i < waiting; i++) {
            String subject = subject();
            Account account = accounts.googleAccount(2, subject);
            Attempt attempt = browser.attempt();
            attempts.add(attempt);
            codes.add(GoogleBrowser.code(browser.callback(attempt, browser.approve(attempt, subject, account.email()))));
        }

        try (var executor = Executors.newFixedThreadPool(waiting + 1);
             var lock = DriverManager.getConnection(environment.getProperty("account.database.shard2.url"),
                     POSTGRES.getUsername(), POSTGRES.getPassword())) {
            lock.setAutoCommit(false);
            lock.createStatement().execute("LOCK TABLE provider_account IN ACCESS EXCLUSIVE MODE");
            var blocked = new ArrayList<Future<ResponseEntity<JsonNode>>>();
            for (int i = 0; i < waiting; i++) {
                Attempt attempt = attempts.get(i);
                String code = codes.get(i);
                blocked.add(executor.submit(() -> browser.exchange(attempt, code)));
            }
            try {
                awaitBlockedOnShard2(waiting);
                var signedIn = executor.submit(() -> browser.post("/api/v1/auth/login",
                        Map.of("identifier", other.email(), "password", AccountFixtures.PASSWORD), null));
                assertThat(signedIn.get(10, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
            } finally {
                lock.rollback();
            }
            for (var result : blocked) {
                // 503 if the wait was longer than a request may take. The code can then be sent again.
                assertThat(result.get(30, TimeUnit.SECONDS).getStatusCode()).isIn(HttpStatus.OK, HttpStatus.SERVICE_UNAVAILABLE);
            }
        }
    }

    @Test
    void codeSurvivesAnAccountMoveInProgress() {
        String subject = subject();
        Account account = accounts.googleAccount(2, subject);
        Attempt attempt = browser.attempt();
        String code = GoogleBrowser.code(browser.callback(attempt, browser.approve(attempt, subject, account.email())));

        account.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", account.id());
        assertThat(browser.exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        account.shard().update("UPDATE shard_account_guard SET mode = 'SERVING' WHERE account_id = ?", account.id());
        assertThat(browser.exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertExpired(browser.exchange(attempt, code));
    }

    @Test
    void codeSurvivesAPlacementReadJustBeforeAMoveEnds() {
        String subject = subject();
        Account account = accounts.googleAccount(2, subject);
        Attempt attempt = browser.attempt();
        String code = GoogleBrowser.code(browser.callback(attempt, browser.approve(attempt, subject, account.email())));

        // What a request sees that read the old shard just before the move changed it: the account is no longer there.
        accounts.recordShard(account, 1);
        assertThat(browser.exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        accounts.recordShard(account, 2);
        assertThat(browser.exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void googleAccountThatChangesCountrySignsInOnItsNewShard() {
        String subject = subject();
        Account account = accounts.googleAccount(1, subject);
        JsonNode before = signIn(subject);

        var headers = new HttpHeaders();
        headers.set(ProfileController.PROVIDER_HEADER, account.id().toString());
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        headers.set(HttpHeaders.IF_MATCH, "1");
        var moved = rest.exchange("/api/v1/providers/me/profile", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("countryOfResidence", "US",
                        "phoneCountryCode", "+1", "phoneNumber", "4155550199"), headers), JsonNode.class);
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);

        // The session moved with the account, and Google finds the account on the other shard.
        assertThat(browser.session(before.path("accessToken").asText()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(browser.session(signIn(subject).path("accessToken").asText()).getBody().path("accountId").asText())
                .isEqualTo(account.id().toString());
        assertThat(accounts.shard2.queryForList("SELECT auth_method FROM app_session WHERE account_id = ?", String.class,
                account.id())).containsExactly("SSO", "SSO");
        assertThat(sessions(account)).isZero();
        // Its phone is still only a contact detail.
        assertThat(accounts.directory.queryForList("SELECT identifier_type FROM login_directory_entry WHERE account_id = ?",
                String.class, account.id())).containsExactly("EMAIL");
    }

    @Test
    void failedSignInDoesNotExtendTheCode() {
        String subject = subject();
        Account account = accounts.googleAccount(2, subject);
        Attempt attempt = browser.attempt();
        String code = GoogleBrowser.code(browser.callback(attempt, browser.approve(attempt, subject, account.email())));

        clock.advance(Duration.ofSeconds(40));
        account.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", account.id());
        assertThat(browser.exchange(attempt, code).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        account.shard().update("UPDATE shard_account_guard SET mode = 'SERVING' WHERE account_id = ?", account.id());
        clock.advance(Duration.ofSeconds(21));
        assertExpired(browser.exchange(attempt, code));
        assertThat(sessions(account)).isZero();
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

            Attempt attempt = browser.attempt();
            var callback = browser.get(other + "/api/v1/auth/google/callback?state=" + FakeGoogle.parameter(attempt.url(), "state")
                    + "&code=" + browser.approve(attempt, subject, "a@example.test"), attempt.cookie());
            assertThat(browser.exchange(attempt, GoogleBrowser.code(callback)).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
    }

    @Test
    void missingCodeReturnsAFieldError() {
        for (var body : List.of(Map.of(), Map.of("code", " "))) {
            var response = browser.post("/api/v1/auth/google/session", body, browser.attempt().cookie());
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(response.getBody().at("/error/fieldErrors").findValuesAsText("field")).containsExactly("code");
        }
    }

    /** Uses its own connection, because the service's connections may be the ones that run out. */
    private static void awaitBlockedOnShard2(int count) throws Exception {
        try (var admin = POSTGRES.createConnection(""); var query = admin.prepareStatement("""
                SELECT count(*) FROM pg_stat_activity WHERE datname = 'account_shard_2' AND wait_event_type = 'Lock'
                """)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            for (int blocked = 0; blocked < count; Thread.sleep(50)) {
                assertThat(System.nanoTime()).as("all sign-ins wait for the shard").isLessThan(deadline);
                try (var rows = query.executeQuery()) {
                    rows.next();
                    blocked = rows.getInt(1);
                }
            }
        }
    }

    private JsonNode signIn(String subject) {
        var issued = browser.signIn(subject, "a@example.test");
        assertThat(issued.getStatusCode()).isEqualTo(HttpStatus.OK);
        return issued.getBody();
    }

    private static void assertRefused(ResponseEntity<?> callback, String error) {
        assertThat(callback.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(callback.getHeaders().getLocation()).asString().isEqualTo(GoogleBrowser.RESULT_PAGE + "error=" + error);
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
