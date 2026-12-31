package com.roomscanner.pp.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.gateway.GatewayApplication;
import com.roomscanner.pp.gateway.security.StubService;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.sync.RedisCommands;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.reactive.context.ReactiveWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-68, BE-U04: two real Gateways that share one real Redis, with stub services. The first trusts no proxy. The second
 * trusts this machine as one, so there a test can choose the caller's address.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.main.cloud-platform=kubernetes", // there Spring Boot believes X-Forwarded-For unless told not to
        "pp.gateway.rate-limit.window=60s",
        "pp.gateway.rate-limit.provider=3",
        "pp.gateway.rate-limit.address=4",
        "pp.gateway.rate-limit.sign-in=2"})
@Testcontainers
class RateLimitTest {

    private static final int PROVIDER = 3;
    private static final int ADDRESS = 4;
    private static final int SIGN_IN = 2;
    private static final String LOGIN = "/api/v1/auth/login";
    private static final String COUNTRIES = "/api/v1/reference/countries";
    private static final String BRANCHES = "/api/v1/branches";
    private static final String PASSWORD = "rate-test";

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", PASSWORD);

    private static final StubService account = new StubService();
    private static final StubService room = new StubService();
    private static ConfigurableApplicationContext secondGateway;
    private static RedisClient client;
    private static RedisCommands<String, String> redis;

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @DynamicPropertySource
    static void redisAndStubs(DynamicPropertyRegistry registry) {
        Stream.of(settings()).map(setting -> setting.split("=", 2))
                .forEach(setting -> registry.add(setting[0], () -> setting[1]));
    }

    private static String[] settings() {
        return new String[] {
                "pp.gateway.rate-limit.redis.host=" + REDIS.getHost(),
                "pp.gateway.rate-limit.redis.port=" + REDIS.getMappedPort(6379),
                "pp.gateway.rate-limit.redis.password=" + PASSWORD,
                "pp.gateway.rate-limit.redis.timeout=5s", // the first command of a run can be slow on a busy machine
                "spring.cloud.discovery.client.simple.instances.account-service[0].uri=" + account.uri(),
                "spring.cloud.discovery.client.simple.instances.room-service[0].uri=" + room.uri()};
    }

    @BeforeAll
    static void start() {
        String[] shared = Stream.concat(Stream.of(settings()), Stream.of("server.port=0", "eureka.client.enabled=false",
                "pp.gateway.rate-limit.provider=" + PROVIDER, "pp.gateway.rate-limit.address=" + ADDRESS,
                "pp.gateway.rate-limit.sign-in=" + SIGN_IN,
                "pp.gateway.rate-limit.trusted-proxies=127.0.0.1/32,::1/128"))
                .map(setting -> "--" + setting).toArray(String[]::new);
        secondGateway = new SpringApplicationBuilder(GatewayApplication.class).run(shared);
        client = RedisClient.create(RedisURI.builder().withHost(REDIS.getHost()).withPort(REDIS.getMappedPort(6379))
                .withPassword(PASSWORD.toCharArray()).build());
        redis = client.connect().sync();
    }

    @AfterAll
    static void stop() {
        secondGateway.close();
        client.shutdown();
        account.stop();
        room.stop();
    }

    @BeforeEach
    void reset() {
        redis.flushall();
        signedInAs(UUID.randomUUID());
        room.answer(200, "[]");
    }

    @Test
    void aProviderOverTheLimitGets429WithRetryAfterAndTheRequestDoesNotReachTheService() throws Exception {
        for (int i = 0; i < PROVIDER; i++) {
            assertThat(get(BRANCHES, "Authorization", "Bearer a").statusCode()).isEqualTo(200);
        }

        assertTooMany(get(BRANCHES, "Authorization", "Bearer a"));

        assertThat(room.received()).hasSize(PROVIDER);
    }

    @Test
    void oneProviderAtTheLimitDoesNotStopAnotherOneAtTheSameAddress() throws Exception {
        repeat(PROVIDER + 1, () -> get(BRANCHES, "Authorization", "Bearer a"));
        assertTooMany(get(BRANCHES, "Authorization", "Bearer a"));

        signedInAs(UUID.randomUUID());

        for (int i = 0; i < PROVIDER; i++) {
            assertThat(get(BRANCHES, "Authorization", "Bearer b").statusCode()).isEqualTo(200);
        }
    }

    @Test
    void requestsWithoutASignInCountForTheAddressAndNotForAProvider() throws Exception {
        for (int i = 0; i < ADDRESS; i++) {
            assertThat(get(COUNTRIES).statusCode()).isEqualTo(200);
        }

        assertTooMany(get(COUNTRIES));

        assertThat(account.received()).hasSize(ADDRESS);
        assertThat(get(BRANCHES, "Authorization", "Bearer a").statusCode()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {LOGIN, "/api/account/register", "/api/account/resend-activation",
            "/api/v1/auth/google/start", "/api/v1/auth/google/registration"})
    void signInAndRegistrationHaveAStricterLimit(String path) throws Exception {
        for (int i = 0; i < SIGN_IN; i++) {
            assertThat(post(path).statusCode()).isEqualTo(200);
        }

        assertTooMany(post(path));

        assertThat(account.received()).hasSize(SIGN_IN);
        assertThat(get(COUNTRIES).statusCode()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/account/activate", "/api/v1/auth/refresh", "/api/v1/auth/logout", "/api/v1/auth/session",
            "/api/v1/auth/google/callback", "/api/v1/auth/google/session"})
    void whatFollowsASignInOrRegistrationHasTheOrdinaryLimit(String path) throws Exception {
        repeat(SIGN_IN, () -> post(LOGIN));

        for (int i = 0; i < ADDRESS; i++) {
            assertThat(post(path).statusCode()).isEqualTo(200);
        }
        assertTooMany(post(path));
    }

    /** Account Service reads some of these as the sign-in address too. */
    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/auth/%6Cogin", "/api/v1/auth/login;a=b", "/api/v1/auth//login",
            "/api/v1/auth/login/", "/api/account//register"})
    void anotherSpellingOfTheSignInAddressHasTheSameLimit(String spelling) throws Exception {
        repeat(SIGN_IN, () -> post(LOGIN));

        assertTooMany(post(spelling));
    }

    @Test
    void aCallerCannotAvoidTheLimitWithAnAddressHeaderOfItsOwn() throws Exception {
        for (int i = 0; i < SIGN_IN; i++) {
            assertThat(post(LOGIN, "X-Forwarded-For", "203.0.113." + i).statusCode()).isEqualTo(200);
        }

        for (String header : List.of("X-Forwarded-For", "X-Real-IP", "Forwarded", "X-Client-IP", "CF-Connecting-IP")) {
            assertTooMany(post(LOGIN, header, header.equals("Forwarded") ? "for=203.0.113.9" : "203.0.113.9"));
        }
    }

    /** Nginx adds the address it sees at the end, so everything before that came from the caller. */
    @Test
    void behindATrustedProxyTheAddressIsTheOneTheProxyAdded() throws Exception {
        int second = secondPort();
        for (int i = 0; i < SIGN_IN; i++) {
            assertThat(post(second, LOGIN, "X-Forwarded-For", "192.0.2." + i + ", 203.0.113.1").statusCode()).isEqualTo(200);
        }

        assertTooMany(post(second, LOGIN, "X-Forwarded-For", "192.0.2.99, 203.0.113.1"));
        assertThat(post(second, LOGIN, "X-Forwarded-For", "203.0.113.1, 203.0.113.2").statusCode()).isEqualTo(200);
    }

    @Test
    void everyCopyOfTheGatewayCountsTogether() throws Exception {
        assertThat(post(port, LOGIN).statusCode()).isEqualTo(200);
        assertThat(post(secondPort(), LOGIN).statusCode()).isEqualTo(200);

        assertTooMany(post(port, LOGIN));
        assertTooMany(post(secondPort(), LOGIN));
    }

    @Test
    void requestsAtTheSameMomentCannotPassTogether() {
        List<CompletableFuture<HttpResponse<String>>> sent = IntStream.range(0, 40)
                .mapToObj(i -> http.sendAsync(request(i % 2 == 0 ? port : secondPort(), LOGIN)
                        .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString()))
                .toList();

        assertThat(sent.stream().map(CompletableFuture::join).filter(response -> response.statusCode() == 200))
                .hasSize(SIGN_IN);
        assertThat(account.received()).hasSize(SIGN_IN);
    }

    @Test
    void theLimitEndsWithTheWindowAndRefusedRequestsDoNotMakeItLonger() throws Exception {
        repeat(SIGN_IN, () -> post(LOGIN));
        String key = redis.keys("*").getFirst();
        assertThat(redis.pttl(key)).isBetween(1L, 60_000L);
        redis.pexpire(key, 20_000);

        assertThat(retryAfter(assertTooMany(post(LOGIN)))).isBetween(15L, 20L);

        redis.pexpire(key, 0);
        assertThat(post(LOGIN).statusCode()).isEqualTo(200);
    }

    /** Without this, a made-up token would cost Account Service one check each, without end. */
    @Test
    void anAddressThatSendsRefusedTokensIsStoppedBeforeTheNextCheck() throws Exception {
        account.answer(401, "{}");
        for (int i = 0; i < ADDRESS; i++) {
            assertThat(get(BRANCHES, "Authorization", "Bearer made-up-" + i).statusCode()).isEqualTo(401);
        }

        assertTooMany(get(BRANCHES, "Authorization", "Bearer made-up"));

        assertThat(account.received()).hasSize(ADDRESS);
        assertThat(get(COUNTRIES).statusCode()).isEqualTo(401); // the stub's answer: public routes are counted apart
    }

    @Test
    void requestsWithoutATokenCountForTheAddress() throws Exception {
        for (int i = 0; i < ADDRESS; i++) {
            assertThat(get(BRANCHES).statusCode()).isEqualTo(401);
        }

        assertTooMany(get(BRANCHES));
    }

    /** An outage of Account Service is not the caller's fault. */
    @Test
    void aSessionThatCouldNotBeCheckedIsNotCounted() throws Exception {
        account.answer(503, "{}");
        repeat(ADDRESS + 1, () -> get(BRANCHES, "Authorization", "Bearer a"));

        assertThat(get(BRANCHES, "Authorization", "Bearer a").statusCode()).isEqualTo(503);
        assertThat(redis.keys("*")).isEmpty();
    }

    private void signedInAs(UUID provider) {
        account.answer(200, "{\"accountId\":\"" + provider + "\"}");
    }

    private HttpResponse<String> assertTooMany(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(retryAfter(response)).isBetween(1L, 60L);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/json");
        var error = json.readTree(response.body()).get("error");
        assertThat(error.get("code").asText()).isEqualTo("TOO_MANY_REQUESTS");
        assertThat(error.get("message").asText()).isNotBlank();
        assertThat(error.get("retryable").asBoolean()).isTrue();
        return response;
    }

    private static long retryAfter(HttpResponse<String> response) {
        return response.headers().firstValueAsLong("Retry-After").orElseThrow();
    }

    private int secondPort() {
        return ((ReactiveWebServerApplicationContext) secondGateway).getWebServer().getPort();
    }

    private HttpResponse<String> get(String path, String... header) throws Exception {
        return http.send(request(port, path, header).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String... header) throws Exception {
        return post(port, path, header);
    }

    private HttpResponse<String> post(int gateway, String path, String... header) throws Exception {
        return http.send(request(gateway, path, header).POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder request(int gateway, String path, String... header) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + gateway + path));
        return header.length == 0 ? request : request.headers(header);
    }

    private interface Call {
        void send() throws Exception;
    }

    private static void repeat(int times, Call call) throws Exception {
        for (int i = 0; i < times; i++) call.send();
    }
}
