package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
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
 * Which shard a sign-in reaches after a real change of country (#293), with no saved email route and with an old one.
 * {@link ProfileMoveRegressionTest} checks what the provider sees after a move. It can't tell the shards apart.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
@DirtiesContext // its timed jobs would wait for the stopped database when all tests end
class SignInAfterCountryMoveTest {
    private static final String REDIS_PASSWORD = "revocation-test";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", REDIS_PASSWORD);

    private static final String ACCESS_KEY = TestKeys.random();
    private static final String REFRESH_KEY = TestKeys.random();
    private static LettuceConnectionFactory connection;
    private static StringRedisTemplate routes;

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;

    @DynamicPropertySource
    static void stores(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        registry.add("account.session.access-key", () -> ACCESS_KEY);
        registry.add("account.session.refresh-key", () -> REFRESH_KEY);
        for (String redis : new String[] {"account.session.revocation-redis", "account.routing.redis"}) {
            registry.add(redis + ".host", REDIS::getHost);
            registry.add(redis + ".port", () -> REDIS.getMappedPort(6379));
            registry.add(redis + ".password", () -> REDIS_PASSWORD);
        }
    }

    @BeforeAll
    static void connect() {
        connection = AccountFixtures.patientRedis(REDIS, REDIS_PASSWORD);
        routes = new StringRedisTemplate(connection);
    }

    @AfterAll
    static void disconnect() {
        connection.destroy();
    }

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @ParameterizedTest
    @CsvSource({"1, US, 2", "2, VN, 1"})
    void signInWithoutASavedRouteReachesTheNewShard(int from, String country, int to) {
        Account account = accounts.activeAccount(from);
        signIn(account.email()); // saves the route that the move has to delete
        assertThat(savedRoute(account)).isEqualTo(route(account, from));
        moveTo(account, country);
        assertThat(savedRoute(account)).isNull();

        assertSignInReaches(to, account, account.phone());
        assertSignInReaches(to, account, account.email());
        assertThat(savedRoute(account)).isEqualTo(route(account, to));
    }

    /** A sign-in that read the directory just before the switch can save the old route after the move deleted it. */
    @ParameterizedTest
    @CsvSource({"1, US, 2", "2, VN, 1"})
    void signInWithAnOldSavedRouteReachesTheNewShard(int from, String country, int to) {
        Account account = accounts.activeAccount(from);
        moveTo(account, country);
        routes.opsForValue().set(routeKey(account), route(account, from));

        assertSignInReaches(to, account, account.phone()); // a phone never uses the saved route
        assertThat(savedRoute(account)).isEqualTo(route(account, from));
        assertSignInReaches(to, account, account.email());
        assertThat(savedRoute(account)).isEqualTo(route(account, to));
    }

    /** The session is saved on the shard that accepted the password, so it shows which one that was. */
    private void assertSignInReaches(int shard, Account account, String identifier) {
        int before = sessions(shard, account);
        signIn(identifier);
        assertThat(sessions(shard, account)).as("sessions on the new shard").isEqualTo(before + 1);
        assertThat(sessions(3 - shard, account)).as("sessions on the old shard").isZero();
    }

    private int sessions(int shard, Account account) {
        JdbcTemplate database = shard == 1 ? accounts.shard1 : accounts.shard2;
        return database.queryForObject("SELECT count(*)::int FROM app_session WHERE account_id = ?", Integer.class,
                account.id());
    }

    private void moveTo(Account account, String country) {
        var headers = new HttpHeaders();
        headers.set(ProfileController.PROVIDER_HEADER, account.id().toString());
        headers.set("If-Match", "1");
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        var moved = rest.exchange("/api/v1/providers/me/profile", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("countryOfResidence", country), headers), JsonNode.class);
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(moved.getBody().path("countryOfResidence").asText()).isEqualTo(country);
    }

    private void signIn(String identifier) {
        var login = rest.postForEntity("/api/v1/auth/login",
                Map.of("identifier", identifier, "password", AccountFixtures.PASSWORD), JsonNode.class);
        assertThat(login.getStatusCode()).as("sign-in with " + identifier).isEqualTo(HttpStatus.OK);
    }

    private static String savedRoute(Account account) {
        return routes.opsForValue().get(routeKey(account));
    }

    private static String routeKey(Account account) {
        return "pp:route:email:" + account.email();
    }

    private static String route(Account account, int shard) {
        return account.id() + "|shard-" + shard;
    }
}
