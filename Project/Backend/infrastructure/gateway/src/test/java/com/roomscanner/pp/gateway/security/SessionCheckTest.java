package com.roomscanner.pp.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The real routes and filters, with stub servers in place of the services. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "pp.gateway.retry-after-seconds=7",
        "pp.gateway.session-check-timeout=2s"}) // as in production: the first check of a run can take half a second
class SessionCheckTest {

    private static final String SESSION = "/api/v1/auth/session";
    private static final String ACCOUNT_ID = "22222222-2222-2222-2222-222222222222";
    private static final String SPOOFED_ID = "99999999-9999-9999-9999-999999999999";
    private static final String LOGO = "/api/v1/providers/" + ACCOUNT_ID + "/logo/44444444-4444-4444-4444-444444444444.webp";
    private static final String VALID_SESSION = """
            {"accountId":"%s","role":"RECEPTIONIST","sessionId":"33333333-3333-3333-3333-333333333333",\
            "expiresAt":"2026-12-23T05:00:00Z"}""".formatted(ACCOUNT_ID);

    private static final StubService account = new StubService();
    private static final StubService room = new StubService();
    private static final Map<String, StubService> others = Stream.of("search-service", "booking-service",
                    "rating-service", "discount-service", "pms-service", "event-service")
            .collect(Collectors.toMap(name -> name, name -> new StubService()));

    private final TestRestTemplate rest;

    private final ObjectMapper json = new ObjectMapper();

    /** The JDK client, because the default Apache one waits for Retry-After and sends a refused request again. */
    SessionCheckTest(@Autowired TestRestTemplate rest) {
        this.rest = rest;
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @DynamicPropertySource
    static void stubsAreTheRegisteredInstances(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.account-service[0].uri", account::uri);
        registry.add("spring.cloud.discovery.client.simple.instances.room-service[0].uri", room::uri);
        others.forEach((name, stub) ->
                registry.add("spring.cloud.discovery.client.simple.instances." + name + "[0].uri", stub::uri));
    }

    @BeforeEach
    void reset() {
        account.answer(200, VALID_SESSION);
        room.answer(200, "[]");
    }

    @AfterAll
    static void stop() {
        account.stop();
        room.stop();
        others.values().forEach(StubService::stop);
    }

    @Test
    void theVerifiedAccountReachesTheServiceAsTheProvider() {
        var response = get("/api/v1/branches", "Bearer good-token");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(account.received()).singleElement().satisfies(check -> {
            assertThat(check.path()).isEqualTo(SESSION);
            assertThat(check.headers().get("Authorization")).isEqualTo("Bearer good-token");
        });
        assertThat(room.received()).singleElement().satisfies(request ->
                assertThat(request.headers().getAll("X-Provider-Id")).containsExactly(ACCOUNT_ID));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bearer good-token", "BEARER good-token"})
    void theBearerSchemeIsAcceptedInAnyCase(String authorization) {
        assertThat(get("/api/v1/branches", authorization).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(room.received()).hasSize(1);
    }

    @Test
    void aSpoofedProviderIdIsReplacedByTheVerifiedOne() {
        get("/api/v1/branches", "Bearer good-token", "X-Provider-Id", SPOOFED_ID);

        assertThat(room.received()).singleElement().satisfies(request ->
                assertThat(request.headers().getAll("X-Provider-Id")).containsExactly(ACCOUNT_ID));
    }

    @Test
    void aRequestWithoutATokenGets401AndGoesNowhere() throws Exception {
        assertInvalidSession(get("/api/v1/branches", null, "X-Provider-Id", SPOOFED_ID));

        assertThat(account.received()).isEmpty();
        assertThat(room.received()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Basic dXNlcjpwYXNz", "Bearer", "good-token"})
    void anotherKindOfCredentialGets401WithoutAskingAccountService(String authorization) throws Exception {
        assertInvalidSession(get("/api/v1/branches", authorization));

        assertThat(account.received()).isEmpty();
        assertThat(room.received()).isEmpty();
    }

    /** Account Service gives this one answer for an expired, altered, revoked or logged-out token (#160). */
    @Test
    void aTokenAccountServiceRefusesGets401AndNeverReachesTheService() throws Exception {
        account.answer(401, "{\"error\":{\"code\":\"INVALID_SESSION\",\"message\":\"x\",\"retryable\":false}}");

        assertInvalidSession(get("/api/v1/branches", "Bearer ended-token"));

        assertThat(room.received()).isEmpty();
    }

    @Test
    void aTokenIsCheckedAgainOnEveryRequestSoALogoutAppliesAtOnce() {
        assertThat(get("/api/v1/branches", "Bearer good-token").getStatusCode()).isEqualTo(HttpStatus.OK);
        account.answer(401, "{}");

        assertThat(get("/api/v1/branches", "Bearer good-token").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /** 503 is Account Service without its stores; 404 is an Account Service from before #160. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"503|{}", "500|{}", "404|{}", "200|{}", "200|not json"})
    void aSessionThatCannotBeCheckedGets503AndNeverReachesTheService(int status, String body) throws Exception {
        account.answer(status, body);

        assertUnavailable(get("/api/v1/branches", "Bearer good-token"));

        assertThat(account.received()).hasSize(1);
        assertThat(room.received()).isEmpty();
    }

    @Test
    void anAccountServiceThatDoesNotAnswerInTimeGets503() throws Exception {
        account.answerAfter(Duration.ofSeconds(3), 200, VALID_SESSION);

        assertUnavailable(get("/api/v1/branches", "Bearer good-token"));

        assertThat(room.received()).isEmpty();
    }

    @Test
    void anErrorFromTheServiceItselfIsPassedOnUnchanged() {
        room.answer(503, "{\"from\":\"room\"}");

        var response = get("/api/v1/branches", "Bearer good-token");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).isEqualTo("{\"from\":\"room\"}");
    }

    /** Longer paths, as the services have them, so a route that lost its {@code /**} is noticed too. */
    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/providers/me/profile", "/api/v1/providers/me/logo",
            "/api/v1/reference/anything-else", "/api/v1/branches/1/rooms", "/api/v1/rooms/1/images", "/api/v1/cities",
            "/api/v1/bookings/1/approve", "/api/v1/bookings/1/cancel", "/api/v1/ratings/summary",
            "/api/v1/discounts/packages/1", "/api/v1/search/anything", "/api/v1/pms/anything", "/api/v1/events/anything"})
    void everyRouteNotMarkedPublicNeedsAToken(String path) throws Exception {
        assertInvalidSession(get(path, null));

        assertThat(account.received()).isEmpty();
    }

    /** Real addresses of each service. A rule that covers only the first part, or names another service, fails here. */
    @ParameterizedTest
    @CsvSource({
            "room-service, /api/v1/branches/{id}/rooms/archived", "room-service, /api/v1/rooms/{id}/images/{id}",
            "room-service, /api/v1/rooms/archived/{id}", "room-service, /api/v1/cities",
            "booking-service, /api/v1/bookings/{id}/approve", "booking-service, /api/v1/bookings/{id}/cancel",
            "rating-service, /api/v1/ratings/summary", "rating-service, /api/v1/ratings/reviews",
            "discount-service, /api/v1/discounts/packages/{id}/start",
            "discount-service, /api/v1/discounts/rooms/{id}/package",
            "search-service, /api/v1/search/providers/{id}/rooms", "search-service, /api/v1/search/rooms/{id}",
            // no endpoints yet, so these two are made up
            "event-service, /api/v1/events/{id}/any", "pms-service, /api/v1/pms/any/{id}"})
    void theFullAddressNeedsATokenAndReachesItsService(String service, String address) throws Exception {
        String path = address.replace("{id}", ACCOUNT_ID);
        StubService expected = service.equals("room-service") ? room : others.get(service);
        expected.answer(200, "{}");

        assertInvalidSession(get(path, null));
        assertThat(expected.received()).isEmpty();
        assertThat(get(path, "Bearer good-token").getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(expected.received()).singleElement().satisfies(request -> assertThat(request.path()).isEqualTo(path));
    }

    /** Only reading a stored logo is public, because an img tag cannot send a token. */
    @ParameterizedTest
    @ValueSource(strings = {"PUT", "POST", "DELETE"})
    void changingALogoNeedsAToken(String method) throws Exception {
        assertInvalidSession(rest.exchange(LOGO, HttpMethod.valueOf(method), HttpEntity.EMPTY, String.class));

        assertThat(account.received()).isEmpty();
    }

    /** Needed before anyone is signed in. Account Service documents the country list as open too (#151). */
    @ParameterizedTest
    @ValueSource(strings = {"/api/account/register", "/api/account/activate", "/api/account/resend-activation",
            "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout", "/api/v1/auth/google/start",
            "/api/v1/auth/google/callback", "/api/v1/auth/google/session", "/api/v1/auth/google/registration",
            "/api/v1/reference/countries", LOGO})
    void publicRoutesNeedNoTokenAndCarryNoProvider(String path) {
        var response = get(path, null, "X-Provider-Id", SPOOFED_ID);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(account.received()).singleElement().satisfies(request -> {
            assertThat(request.path()).isEqualTo(path);
            assertThat(request.headers().contains("X-Provider-Id")).isFalse();
        });
    }

    private void assertInvalidSession(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertError(response, "INVALID_SESSION", false);
    }

    private void assertUnavailable(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("7");
        assertError(response, "TEMPORARILY_UNAVAILABLE", true);
    }

    private void assertError(ResponseEntity<String> response, String code, boolean retryable) throws Exception {
        JsonNode error = json.readTree(response.getBody()).get("error");
        assertThat(error.get("code").asText()).isEqualTo(code);
        assertThat(error.get("retryable").asBoolean()).isEqualTo(retryable);
        assertThat(error.get("message").asText()).isNotBlank();
    }

    private ResponseEntity<String> get(String path, String authorization, String... header) {
        var headers = new HttpHeaders();
        if (authorization != null) headers.set("Authorization", authorization);
        if (header.length > 0) headers.set(header[0], header[1]);
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }
}
