package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-49b (#157): what a provider sees after a change of country of residence, through HTTP only. The test plays the
 * Gateway: it signs in, checks the access token at {@code /api/v1/auth/session} and calls the profile as the provider
 * the session names. The databases are used only to seed accounts and the test country.
 *
 * <p>Every case runs for both moves. TH is a test-only country on shard 1, so VN to TH stays on the same shard. US is
 * on shard 2, so VN to US moves the account (M2-28c). This is not the live Gateway check, which is recorded apart.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
class ProfileMoveRegressionTest {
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
    @MockitoBean JavaMailSender mail;

    /** The two moves of #157. Both start from VN on shard 1. */
    enum Move {
        SAME_SHARD("TH", "+66", "8"),
        CROSS_SHARD("US", "+1", "202");

        final String country;
        final String dialCode;
        final String numberPrefix;

        Move(String country, String dialCode, String numberPrefix) {
            this.country = country;
            this.dialCode = dialCode;
            this.numberPrefix = numberPrefix;
        }

        String newNumber() {
            return numberPrefix + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000);
        }
    }

    record Tokens(String access, String refresh) {}

    @DynamicPropertySource
    static void stores(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        registry.add("account.session.access-key", () -> ACCESS_KEY);
        registry.add("account.session.refresh-key", () -> REFRESH_KEY);
        registry.add("account.session.revocation-redis.host", REDIS::getHost);
        registry.add("account.session.revocation-redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("account.session.revocation-redis.password", () -> "revocation-test");
        // Sign-in reads placements through the routing cache (#229). Without its own Redis it would always fall
        // back to the directory, and a stale cache after a move would stay hidden.
        registry.add("account.routing.redis.host", REDIS::getHost);
        registry.add("account.routing.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("account.routing.redis.password", () -> "revocation-test");
    }

    @BeforeEach
    void setUp() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        // Test data only: the reference data maps no second country to shard 1.
        accounts.directory.update("INSERT INTO country (country_code, display_name) VALUES ('TH', 'Thailand') "
                + "ON CONFLICT DO NOTHING");
        accounts.directory.update("INSERT INTO residence_shard_map (country_code, shard_id) VALUES ('TH', 1) "
                + "ON CONFLICT DO NOTHING");
        // ON CONFLICT keeps an existing mapping, so check that each move is still the one its name says.
        for (String[] expected : new String[][] {{"VN", "1"}, {"TH", "1"}, {"US", "2"}}) {
            assertThat(accounts.directory.queryForObject(
                    "SELECT shard_id FROM residence_shard_map WHERE country_code = ?", Integer.class, expected[0]))
                    .as("shard of " + expected[0]).isEqualTo(Integer.parseInt(expected[1]));
        }
    }

    @ParameterizedTest
    @EnumSource(Move.class)
    void theProfileReadRightAfterTheMoveIsFreshAndKeepsTheProvider(Move move) {
        Account account = accounts.activeAccount(1);
        // Test data only: the provider can't set these through PATCH, and the move must keep the whole record.
        account.shard().update("""
                UPDATE provider_account SET display_name = 'Fixture Lodge by the Sea',
                    city = 'Da Nang', category = 'HOTEL',
                    logo = '{"url": "https://cdn.example.test/logo.webp", "width": 256, "height": 256, "sizeBytes": 4096}'
                WHERE account_id = ?""", account.id());
        UUID provider = providerOf(signIn(account.email()));
        JsonNode before = profile(provider).getBody();
        assertThat(before.path("countryOfResidence").asText()).isEqualTo("VN");
        assertThat(before.path("displayName").asText()).isEqualTo("Fixture Lodge by the Sea");
        assertThat(before.path("city").asText()).isEqualTo("Da Nang");
        assertThat(before.path("category").asText()).isEqualTo("HOTEL");
        assertThat(before.at("/logo/url").asText()).isEqualTo("https://cdn.example.test/logo.webp");

        var moved = edit(provider, 1, UUID.randomUUID(), Map.of("countryOfResidence", move.country));

        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(moved.getBody().path("accountId").asText()).isEqualTo(account.id().toString());
        assertThat(moved.getBody().path("countryOfResidence").asText()).isEqualTo(move.country);
        assertThat(moved.getBody().path("version").asLong()).isEqualTo(2);
        var read = profile(provider);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(read.getBody()).isEqualTo(moved.getBody());
        // Nothing else the provider sees has changed.
        assertThat(without(read.getBody(), "version", "countryOfResidence"))
                .isEqualTo(without(before, "version", "countryOfResidence"));
    }

    @ParameterizedTest
    @EnumSource(Move.class)
    void emailAndPhoneSignInAfterTheMoveReachTheSameProvider(Move move) {
        Account account = accounts.activeAccount(1);
        moveTo(account, move);

        for (String identifier : new String[] {account.email(), account.phone()}) {
            var login = login(identifier, AccountFixtures.PASSWORD);
            assertThat(login.getStatusCode()).as(identifier).isEqualTo(HttpStatus.OK);
            UUID provider = providerOf(tokens(login));
            assertThat(provider).as(identifier).isEqualTo(account.id());
            assertThat(profile(provider).getBody().path("countryOfResidence").asText()).isEqualTo(move.country);
        }
    }

    @ParameterizedTest
    @EnumSource(Move.class)
    void aSessionOpenedBeforeTheMoveKeepsWorking(Move move) {
        Account account = accounts.activeAccount(1);
        Tokens open = signIn(account.phone());

        moveTo(account, move);

        assertThat(providerOf(open)).isEqualTo(account.id());
        var refreshed = post("/api/v1/auth/refresh", Map.of("refreshToken", open.refresh()));
        assertThat(refreshed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(providerOf(tokens(refreshed))).isEqualTo(account.id());
    }

    @ParameterizedTest
    @EnumSource(Move.class)
    void aWrongPasswordAfterTheMoveIsRejectedLikeAnUnknownAccount(Move move) {
        Account account = accounts.activeAccount(1);
        moveTo(account, move);

        var unknown = login("nobody-" + UUID.randomUUID() + "@example.test", AccountFixtures.PASSWORD);
        var wrong = login(account.email(), "Wrong7!");

        assertThat(wrong.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(wrong.getBody().at("/error/code").asText()).isEqualTo("SIGN_IN_REJECTED");
        assertThat(wrong.getBody()).isEqualTo(unknown.getBody());
    }

    @ParameterizedTest
    @EnumSource(Move.class)
    void aRepeatedMoveRequestReturnsTheFirstResponseAndSavesNothingMore(Move move) {
        Account account = accounts.activeAccount(1);
        UUID provider = providerOf(signIn(account.email()));
        UUID key = UUID.randomUUID();
        var first = edit(provider, 1, key, Map.of("countryOfResidence", move.country));

        var repeat = edit(provider, 1, key, Map.of("countryOfResidence", move.country));

        assertThat(repeat.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(repeat.getBody()).isEqualTo(first.getBody());
        assertThat(profile(provider).getBody().path("version").asLong()).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(Move.class)
    void aPhoneChangedWithTheMoveSignsInAndTheOldOneNoLongerDoes(Move move) {
        Account account = accounts.activeAccount(1);
        UUID provider = providerOf(signIn(account.email()));
        String number = move.newNumber();

        var moved = edit(provider, 1, UUID.randomUUID(), Map.of("countryOfResidence", move.country,
                "phoneCountryCode", move.dialCode, "phoneNumber", number));

        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(moved.getBody().path("phoneCountryCode").asText()).isEqualTo(move.dialCode);
        assertThat(moved.getBody().path("phoneNumber").asText()).isEqualTo(number);
        assertThat(providerOf(signIn(move.dialCode + number))).isEqualTo(account.id());
        assertThat(login(account.phone(), AccountFixtures.PASSWORD).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @ParameterizedTest
    @EnumSource(Move.class)
    void anEditMadeBeforeTheMoveRepeatedAfterItReturnsItsFirstResponse(Move move) {
        Account account = accounts.activeAccount(1);
        UUID provider = providerOf(signIn(account.email()));
        UUID key = UUID.randomUUID();
        var first = edit(provider, 1, key, Map.of("city", "Old Quarter"));
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        var moved = edit(provider, 2, UUID.randomUUID(), Map.of("countryOfResidence", move.country));
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);

        var repeat = edit(provider, 1, key, Map.of("city", "Old Quarter"));

        assertThat(repeat.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(repeat.getBody()).isEqualTo(first.getBody());
        assertThat(profile(provider).getBody()).isEqualTo(moved.getBody());
    }

    @ParameterizedTest
    @EnumSource(Move.class)
    void theNextEditIsSavedWhereTheAccountNowLives(Move move) {
        Account account = accounts.activeAccount(1);
        moveTo(account, move);
        UUID provider = providerOf(signIn(account.email()));

        var edited = edit(provider, 2, UUID.randomUUID(), Map.of("city", "Harbour Town"));

        assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode read = profile(provider).getBody();
        assertThat(read.path("city").asText()).isEqualTo("Harbour Town");
        assertThat(read.path("countryOfResidence").asText()).isEqualTo(move.country);
        assertThat(read.path("version").asLong()).isEqualTo(3);
    }

    @Test
    void bothMovesInTurnAndBackKeepTheProviderAndItsSignIn() {
        Account account = accounts.activeAccount(1);
        UUID provider = providerOf(signIn(account.email()));
        long version = 1;

        for (String country : new String[] {"TH", "US", "TH", "VN"}) {
            var moved = edit(provider, version, UUID.randomUUID(), Map.of("countryOfResidence", country));
            assertThat(moved.getStatusCode()).as(country).isEqualTo(HttpStatus.OK);
            version = moved.getBody().path("version").asLong();
            assertThat(profile(provider).getBody().path("countryOfResidence").asText()).as(country).isEqualTo(country);
            assertThat(providerOf(signIn(account.email()))).as(country).isEqualTo(account.id());
            assertThat(providerOf(signIn(account.phone()))).as(country).isEqualTo(account.id());
        }
        assertThat(version).isEqualTo(5);
    }

    /** Moves the account with its first edit, as the provider would on the Profile page. */
    private void moveTo(Account account, Move move) {
        UUID provider = providerOf(signIn(account.email()));
        var moved = edit(provider, 1, UUID.randomUUID(), Map.of("countryOfResidence", move.country));
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(moved.getBody().path("countryOfResidence").asText()).isEqualTo(move.country);
    }

    private Tokens signIn(String identifier) {
        var login = login(identifier, AccountFixtures.PASSWORD);
        assertThat(login.getStatusCode()).as("sign-in with " + identifier).isEqualTo(HttpStatus.OK);
        return tokens(login);
    }

    /** What the Gateway does with an access token: the session check names the provider for X-Provider-Id. */
    private UUID providerOf(Tokens tokens) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(tokens.access());
        var session = rest.exchange("/api/v1/auth/session", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(session.getStatusCode()).isEqualTo(HttpStatus.OK);
        return UUID.fromString(session.getBody().path("accountId").asText());
    }

    private ResponseEntity<JsonNode> login(String identifier, String password) {
        return post("/api/v1/auth/login", Map.of("identifier", identifier, "password", password));
    }

    private ResponseEntity<JsonNode> post(String path, Map<String, String> body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> profile(UUID provider) {
        var headers = new HttpHeaders();
        headers.set(ProfileController.PROVIDER_HEADER, provider.toString());
        return rest.exchange(PROFILE, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> edit(UUID provider, long version, UUID key, Map<String, String> body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(ProfileController.PROVIDER_HEADER, provider.toString());
        headers.set("If-Match", Long.toString(version));
        headers.set("Idempotency-Key", key.toString());
        return rest.exchange(PROFILE, HttpMethod.PATCH, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private static Tokens tokens(ResponseEntity<JsonNode> response) {
        return new Tokens(response.getBody().path("accessToken").asText(),
                response.getBody().path("refreshToken").asText());
    }

    private static JsonNode without(JsonNode profile, String... fields) {
        ObjectNode copy = profile.deepCopy();
        copy.remove(List.of(fields));
        return copy;
    }
}
