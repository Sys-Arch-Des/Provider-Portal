package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Clock;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/** Drives the Google steps the way a browser and the web app do, with cookies handled by hand. */
final class GoogleBrowser {
    static final String RESULT_PAGE = "http://localhost:5173/sign-in/google#";

    private final TestRestTemplate rest;
    private final FakeGoogle google;
    private final Clock clock;

    GoogleBrowser(TestRestTemplate rest, FakeGoogle google, Clock clock) {
        this.rest = rest;
        this.google = google;
        this.clock = clock;
        // This client neither retries a 401 nor follows the callback's redirect.
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    /** One browser that has started: the address it is sent to and the cookie it holds. */
    record Attempt(String url, String cookie) {}

    ResponseEntity<JsonNode> start() {
        return post("/api/v1/auth/google/start", Map.of(), null);
    }

    Attempt attempt() {
        var response = start();
        return new Attempt(response.getBody().path("authorizationUrl").asText(), cookie(response));
    }

    String approve(Attempt attempt, String subject, String email) {
        return google.approve(attempt.url(), subject, email, clock.instant(), claims -> claims);
    }

    ResponseEntity<JsonNode> callback(Attempt attempt, String googleCode) {
        return get("/api/v1/auth/google/callback?state=" + FakeGoogle.parameter(attempt.url(), "state")
                + "&code=" + googleCode + "&scope=email%20openid&authuser=0&prompt=none", attempt.cookie());
    }

    ResponseEntity<JsonNode> exchange(Attempt attempt, String code) {
        return post("/api/v1/auth/google/session", Map.of("code", code), attempt.cookie());
    }

    /** Every step from the button to the answer the web app gets for its code. */
    ResponseEntity<JsonNode> signIn(String subject, String email) {
        Attempt attempt = attempt();
        return exchange(attempt, code(callback(attempt, approve(attempt, subject, email))));
    }

    ResponseEntity<JsonNode> session(String accessToken) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        return rest.exchange("/api/v1/auth/session", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    ResponseEntity<JsonNode> get(String url, String cookie) {
        return rest.exchange(URI.create(url), HttpMethod.GET, new HttpEntity<>(headers(cookie)), JsonNode.class);
    }

    ResponseEntity<JsonNode> post(String path, Object body, String cookie) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers(cookie)), JsonNode.class);
    }

    static String cookie(ResponseEntity<?> response) {
        return response.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0];
    }

    static String code(ResponseEntity<?> callback) {
        assertThat(callback.getHeaders().getLocation()).asString().startsWith(RESULT_PAGE + "code=");
        return callback.getHeaders().getLocation().toString().substring((RESULT_PAGE + "code=").length());
    }

    private static HttpHeaders headers(String cookie) {
        var headers = new HttpHeaders();
        if (cookie != null) headers.set(HttpHeaders.COOKIE, cookie);
        return headers;
    }
}
