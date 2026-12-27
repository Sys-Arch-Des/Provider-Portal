package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import({AccountFixtures.class, GoogleRegistrationTest.FakeTime.class})
@Testcontainers
class GoogleRegistrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private static final FakeGoogle GOOGLE = new FakeGoogle();
    private static final AtomicInteger PHONES = new AtomicInteger(10_000_000);

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;
    @Autowired RegistrationService registration;
    @Autowired GoogleRegistration googleRegistration;
    @Autowired MutableClock clock;
    private GoogleBrowser browser;

    @TestConfiguration
    static class FakeTime {
        @Bean
        @Primary
        MutableClock fakeClock() {
            return new MutableClock(Instant.now());
        }
    }

    @DynamicPropertySource
    static void stores(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        String registrationKey = TestKeys.random();
        registry.add("account.registration.key", () -> registrationKey);
        String accessKey = TestKeys.random();
        registry.add("account.session.access-key", () -> accessKey);
        String refreshKey = TestKeys.random();
        registry.add("account.session.refresh-key", () -> refreshKey);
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
    void newGoogleUserCompletesTheFormAndIsSignedInOnTheShardOfTheCountry() {
        for (String country : List.of("VN", "US")) {
            String subject = subject();
            // The local email format allows neither the dot nor the plus. Google's address is accepted as it is.
            String email = "First.Last+" + subject + "@Example.test";
            var required = browser.signIn(subject, email);
            assertThat(required.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(required.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(required.getBody().path("email").asText()).isEqualTo(email.toLowerCase());
            assertThat(accountsWith(email)).isZero();

            var details = details(required, country);
            var created = submit(details);
            assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(created.getHeaders().getCacheControl()).isEqualTo("no-store");
            UUID id = accountOf(created);

            JdbcTemplate shard = country.equals("VN") ? accounts.shard1 : accounts.shard2;
            assertThat(shard.queryForMap("""
                    SELECT company_name, address, country_of_residence, email, phone, auth_method, account_status,
                           password_hash FROM provider_account WHERE account_id = ?
                    """, id))
                    .containsEntry("company_name", "Google Lodge").containsEntry("address", "2 Lake Road")
                    .containsEntry("country_of_residence", country).containsEntry("email", email.toLowerCase())
                    .containsEntry("phone", details.get("phone")).containsEntry("auth_method", "SSO")
                    .containsEntry("account_status", "ACTIVE").containsEntry("password_hash", null);
            assertThat(shard.queryForObject("SELECT count(*) FROM activation_challenge WHERE account_id = ?",
                    Long.class, id)).isZero();

            // A return visit opens the same account.
            var returned = browser.signIn(subject, email);
            assertThat(returned.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(accountOf(returned)).isEqualTo(id);
        }
    }

    @Test
    void passwordSignInIsRefusedForAGoogleAccount() {
        for (String email : List.of("plain-" + subject() + "@example.test", "dotted." + subject() + "@example.test")) {
            String subject = subject();
            var details = details(browser.signIn(subject, email), "VN");
            assertThat(submit(details).getStatusCode()).isEqualTo(HttpStatus.OK);
            for (String identifier : List.of(email, details.get("phone"))) {
                var refused = browser.post("/api/v1/auth/login",
                        Map.of("identifier", identifier, "password", AccountFixtures.PASSWORD), null);
                assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                assertThat(errorCode(refused)).isEqualTo("SIGN_IN_REJECTED");
            }
        }
    }

    @Test
    void contactPhoneIsNotASignInIdentifier() {
        Account local = accounts.activeAccount(1);
        var details = details(browser.signIn(subject(), subject() + "@example.test"), "VN");
        details.put("phone", local.phone());
        var created = submit(details);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID id = accountOf(created);
        assertThat(identifiers(id)).containsExactly("EMAIL:CURRENT");

        // Changing it on the profile must not claim it either, or it would block a password account's number.
        String version = "1";
        String phone = phone();
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Provider-Id", id.toString());
        headers.set("If-Match", version);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        for (String number : List.of(phone, local.phone())) {
            headers.set("Idempotency-Key", UUID.randomUUID().toString());
            var saved = rest.exchange("/api/v1/providers/me/profile", HttpMethod.PATCH, new HttpEntity<>(
                    Map.of("phoneCountryCode", "+84", "phoneNumber", number.substring(3)), headers), JsonNode.class);
            assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(accounts.shard1.queryForObject("SELECT phone FROM provider_account WHERE account_id = ?",
                    String.class, id)).isEqualTo(number);
            assertThat(identifiers(id)).containsExactly("EMAIL:CURRENT");
            headers.set("If-Match", saved.getBody().path("version").asText());
        }
        assertThat(accounts.directory.queryForObject("""
                SELECT account_id FROM login_directory_entry WHERE identifier_type = 'PHONE' AND identifier_value = ?
                """, UUID.class, local.phone())).isEqualTo(local.id());
    }

    @Test
    void emailOfAnExistingAccountStopsTheRegistration() {
        Account local = accounts.activeAccount(2);
        var refused = browser.signIn(subject(), local.email().toUpperCase());
        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(errorCode(refused)).isEqualTo("GOOGLE_EMAIL_IN_USE");
        assertThat(refused.getBody().at("/error/message").asText()).contains("the way you registered");

        // Another account can take the email while the form is open.
        String email = "late-" + subject() + "@example.test";
        String late = subject();
        var details = details(browser.signIn(late, email), "VN");
        assertThat(submit(details(browser.signIn(subject(), email), "VN")).getStatusCode()).isEqualTo(HttpStatus.OK);
        refused = submit(details);
        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(errorCode(refused)).isEqualTo("GOOGLE_EMAIL_IN_USE");
        assertThat(accountsWith(email)).isEqualTo(1);
        assertThat(accounts.directory.queryForObject("SELECT count(*) FROM sso_identity WHERE subject = ?", Long.class,
                late)).isZero();
    }

    @Test
    void formErrorsAreReportedByFieldAndTheAttemptStaysOpen() {
        var required = browser.signIn(subject(), subject() + "@example.test");
        var details = details(required, "VN");
        var invalid = submit(Map.of("registrationToken", details.get("registrationToken"), "companyName", " ",
                "countryOfResidence", "Vietnam", "phone", "0901"));
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalid.getBody().at("/error/fieldErrors").findValuesAsText("field"))
                .containsExactlyInAnyOrder("companyName", "address", "countryOfResidence", "phone");

        details.put("countryOfResidence", "AU");
        assertThat(submit(details).getBody().at("/error/fieldErrors").findValuesAsText("field"))
                .containsExactly("countryOfResidence");
        details.put("countryOfResidence", "VN");
        assertThat(submit(details).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void passwordAndEmailInTheRequestAreRefused() {
        var required = browser.signIn(subject(), subject() + "@example.test");
        for (String field : List.of("password", "confirmPassword", "email")) {
            var details = details(required, "VN");
            details.put(field, "other@example.test");
            var refused = submit(details);
            assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(refused.getBody().at("/error/fieldErrors").findValuesAsText("field")).containsExactly("body");
        }
    }

    @Test
    void registrationTokenExpiresAndOnlyTheNewestOneWorks() {
        String subject = subject();
        String email = subject + "@example.test";
        var first = details(browser.signIn(subject, email), "VN");
        var second = details(browser.signIn(subject, email), "VN");
        assertExpired(submit(first));
        for (String token : List.of("", "x", UUID.randomUUID() + ".secret", "not-a-uuid.secret")) {
            first.put("registrationToken", token);
            assertExpired(submit(first));
        }

        clock.advance(Duration.ofMinutes(30).plusSeconds(1)); // PostgreSQL rounds the start time to microseconds.
        assertExpired(submit(second));
        assertThat(attempts(subject)).containsExactly("STARTED");
        assertThat(submit(details(browser.signIn(subject, email), "VN")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(attempts(subject)).containsExactly("COMPLETE");
    }

    @Test
    void keyOfAPasswordRegistrationIsNoRegistrationToken() {
        Account local = accounts.activeAccount(1);
        UUID attempt = accounts.directory.queryForObject(
                "SELECT registration_attempt_id FROM account_placement WHERE account_id = ?", UUID.class, local.id());
        accounts.directory.update("""
                UPDATE registration_attempt SET attempt_token_hash = ?, completed_at = ? WHERE attempt_id = ?
                """, RegistrationSecrets.hash("password-registration-key"), Timestamp.from(clock.instant()), attempt);
        assertExpired(submit(Map.of("registrationToken", attempt + ".password-registration-key", "companyName", "Lodge",
                "address", "1 Lake Road", "countryOfResidence", "VN", "phone", phone())));
    }

    @Test
    void registrationTokenSignsInAgainOnlyShortlyAfterTheAccountIsCreated() {
        String subject = subject();
        String email = subject + "@example.test";
        var details = details(browser.signIn(subject, email), "VN");
        clock.advance(Duration.ofMinutes(29));
        UUID id = accountOf(submit(details));

        // The answer may have been lost, even at the very end of the form's 30 minutes.
        clock.advance(Duration.ofSeconds(110));
        var repeated = submit(details);
        assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accountOf(repeated)).isEqualTo(id);

        // The repeat does not extend the time.
        clock.advance(Duration.ofSeconds(11));
        assertExpired(submit(details));
        assertThat(accountOf(browser.signIn(subject, email))).isEqualTo(id);
    }

    @Test
    void googleAccountWithoutAVerifiedEmailCannotRegister() {
        String subject = subject();
        var attempt = browser.attempt();
        String code = GOOGLE.approve(attempt.url(), subject, "unverified@example.test", clock.instant(),
                claims -> claims.claim("email_verified", false));
        assertThat(browser.callback(attempt, code).getHeaders().getLocation()).asString()
                .isEqualTo(GoogleBrowser.RESULT_PAGE + "error=GOOGLE_SIGN_IN_FAILED");
        assertThat(attempts(subject)).isEmpty();
    }

    @RepeatedTest(10)
    void simultaneousSubmissionsCreateOneAccount() throws Exception {
        String subject = subject();
        String email = subject + "@example.test";
        var details = details(browser.signIn(subject, email), "US");
        int requests = 4;
        var ready = new CyclicBarrier(requests);
        var created = new ArrayList<UUID>();
        try (var executor = Executors.newFixedThreadPool(requests)) {
            var results = new ArrayList<Future<ResponseEntity<JsonNode>>>();
            for (int request = 0; request < requests; request++) {
                results.add(executor.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return submit(details);
                }));
            }
            for (var result : results) {
                var response = result.get(30, TimeUnit.SECONDS);
                assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
                created.add(accountOf(response));
            }
        }
        assertThat(created).hasSize(requests).containsOnly(created.getFirst());
        assertThat(accountsWith(email)).isEqualTo(1);
        assertThat(attempts(subject)).containsExactly("COMPLETE");
    }

    @Test
    void returningToGoogleFinishesARegistrationThatStoppedAtTheShard() {
        String subject = subject();
        String email = subject + "@example.test";
        var details = details(browser.signIn(subject, email), "VN");
        whileShardRefuses(accounts.shard1, email, () -> {
            var stopped = submit(details);
            assertThat(stopped.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(browser.signIn(subject, email).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        });
        assertThat(attempts(subject)).containsExactly("PENDING");

        // The saved details belong to the reserved place, so a different form cannot replace them.
        var changed = new HashMap<>(details);
        changed.put("companyName", "Another Lodge");
        var refused = submit(changed);
        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(errorCode(refused)).isEqualTo("IDEMPOTENCY_CONFLICT");

        var finished = browser.signIn(subject, email);
        assertThat(finished.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accounts.shard1.queryForObject("SELECT company_name FROM provider_account WHERE account_id = ?",
                String.class, accountOf(finished))).isEqualTo("Google Lodge");
        assertThat(attempts(subject)).containsExactly("COMPLETE");
        assertThat(accounts.directory.queryForObject("SELECT count(*) FROM registration_attempt WHERE sso_subject = ? AND accepted_fields IS NOT NULL",
                Long.class, subject)).isZero();
    }

    @Test
    void sameSubmissionCanBeSentAgainAfterAFailure() {
        String subject = subject();
        String email = subject + "@example.test";
        var details = details(browser.signIn(subject, email), "US");
        whileShardRefuses(accounts.shard2, email,
                () -> assertThat(submit(details).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(submit(details).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accountsWith(email)).isEqualTo(1);
    }

    @Test
    void recoveryFinishesARegistrationTheShardAlreadySaved() {
        String subject = subject();
        String email = subject + "@example.test";
        var created = submit(details(browser.signIn(subject, email), "VN"));
        UUID id = accountOf(created);
        // The service stopped after the shard saved the account and before the directory recorded it.
        accounts.directory.update("UPDATE registration_attempt SET status = 'PENDING' WHERE sso_subject = ?", subject);
        accounts.directory.update("UPDATE login_directory_entry SET state = 'RESERVED' WHERE account_id = ?", id);
        accounts.directory.update("UPDATE account_placement SET status = 'RESERVED', reserved_at = now() - interval '16 minutes' WHERE account_id = ?", id);

        registration.recoverRegistrations();
        assertThat(attempts(subject)).containsExactly("COMPLETE");
        assertThat(identifiers(id)).containsExactly("EMAIL:CURRENT");
        assertThat(accountOf(browser.signIn(subject, email))).isEqualTo(id);
    }

    @Test
    void recoveryReleasesARegistrationTheShardNeverSaved() {
        String subject = subject();
        String email = subject + "@example.test";
        var details = details(browser.signIn(subject, email), "VN");
        whileShardRefuses(accounts.shard1, email, () -> submit(details));
        accounts.directory.update("""
                UPDATE account_placement SET reserved_at = now() - interval '16 minutes'
                 WHERE account_id = (SELECT account_id FROM sso_identity WHERE subject = ?)
                """, subject);

        registration.recoverRegistrations();
        assertThat(attempts(subject)).containsExactly("CANCELLED");
        assertThat(accounts.directory.queryForObject("SELECT count(*) FROM sso_identity WHERE subject = ?", Long.class,
                subject)).isZero();
        assertExpired(submit(details));
        // Both the email and the Google account are free again.
        assertThat(submit(details(browser.signIn(subject, email), "US")).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void recoveryDeletesFormsThatWereNeverSubmitted() {
        String abandoned = subject();
        browser.signIn(abandoned, abandoned + "@example.test");
        String open = subject();
        browser.signIn(open, open + "@example.test");
        accounts.directory.update("UPDATE registration_attempt SET started_at = ? WHERE sso_subject = ?",
                Timestamp.from(clock.instant().minus(Duration.ofMinutes(31))), abandoned);

        googleRegistration.deleteAbandonedForms();
        assertThat(attempts(abandoned)).isEmpty();
        assertThat(attempts(open)).containsExactly("STARTED");
    }

    private static Map<String, String> details(ResponseEntity<JsonNode> required, String country) {
        assertThat(required.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        var details = new HashMap<String, String>();
        details.put("registrationToken", required.getBody().path("registrationToken").asText());
        details.put("companyName", "Google Lodge");
        details.put("address", "2 Lake Road");
        details.put("countryOfResidence", country);
        details.put("phone", phone());
        return details;
    }

    private ResponseEntity<JsonNode> submit(Map<String, String> details) {
        return browser.post("/api/v1/auth/google/registration", details, null);
    }

    private UUID accountOf(ResponseEntity<JsonNode> issued) {
        return UUID.fromString(browser.session(issued.getBody().path("accessToken").asText()).getBody()
                .path("accountId").asText());
    }

    private void whileShardRefuses(JdbcTemplate shard, String email, Runnable work) {
        shard.execute("ALTER TABLE provider_account ADD CONSTRAINT refuse_for_test CHECK (email <> '" + email + "') NOT VALID");
        try {
            work.run();
        } finally {
            shard.execute("ALTER TABLE provider_account DROP CONSTRAINT refuse_for_test");
        }
    }

    private long accountsWith(String email) {
        String sql = "SELECT count(*) FROM provider_account WHERE email = lower(?)";
        return accounts.shard1.queryForObject(sql, Long.class, email) + accounts.shard2.queryForObject(sql, Long.class, email);
    }

    private List<String> identifiers(UUID account) {
        return accounts.directory.queryForList("""
                SELECT identifier_type || ':' || state FROM login_directory_entry WHERE account_id = ?
                """, String.class, account);
    }

    private List<String> attempts(String subject) {
        return accounts.directory.queryForList("SELECT status FROM registration_attempt WHERE sso_subject = ?",
                String.class, subject);
    }

    private static String errorCode(ResponseEntity<JsonNode> response) {
        return response.getBody().at("/error/code").asText();
    }

    private static void assertExpired(ResponseEntity<JsonNode> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(errorCode(response)).isEqualTo("GOOGLE_SIGN_IN_EXPIRED");
    }

    private static String subject() {
        return "google-" + UUID.randomUUID();
    }

    private static String phone() {
        return "+849" + PHONES.incrementAndGet();
    }
}
