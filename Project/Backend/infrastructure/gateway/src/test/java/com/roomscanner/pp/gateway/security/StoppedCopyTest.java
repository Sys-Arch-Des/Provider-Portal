package com.roomscanner.pp.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.discovery.simple.reactive.SimpleReactiveDiscoveryProperties;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/** Two copies of Account Service are registered and one of them is gone: everyone can keep working (#308, point 17). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.cloud.loadbalancer.cache.enabled=false",
        "pp.gateway.session-check-timeout=2s"})
class StoppedCopyTest {

    private static final String VALID_SESSION = "{\"accountId\":\"22222222-2222-2222-2222-222222222222\"}";

    private final StubService stopped = new StubService();
    private final StubService running = new StubService();
    private final StubService room = new StubService();
    private final TestRestTemplate rest;

    @Autowired
    private SimpleReactiveDiscoveryProperties discovery;

    /** The JDK client, because the default Apache one waits for Retry-After and sends a refused request again. */
    StoppedCopyTest(@Autowired TestRestTemplate rest) {
        this.rest = rest;
        var http = new JdkClientHttpRequestFactory();
        http.setReadTimeout(Duration.ofSeconds(10)); // a request that hangs fails its test
        rest.getRestTemplate().setRequestFactory(http);
    }

    @BeforeEach
    void registerTheCopies() {
        register(instance(stopped));
        stopped.answer(200, VALID_SESSION);
        running.answer(200, VALID_SESSION);
    }

    private void register(DefaultServiceInstance firstCopy) {
        discovery.setInstances(Map.of("account-service", List.of(firstCopy, instance(running)),
                "room-service", List.of(instance(room))));
    }

    @AfterEach
    void stop() {
        stopped.stop();
        running.stop();
        room.stop();
    }

    @Test
    void aSessionIsCheckedByTheCopyThatStillRuns() {
        stopped.stop();

        assertThat(statusesOf(10, HttpMethod.GET, "/api/v1/branches", null)).containsOnly(HttpStatus.OK);

        assertThat(running.received()).hasSize(10);
        assertThat(room.received()).hasSize(10);
    }

    @ParameterizedTest
    @CsvSource({"POST, /api/v1/auth/refresh", "POST, /api/v1/auth/logout", "POST, /api/account/register",
            "GET, /api/v1/reference/countries", "GET, /api/v1/providers/me/profile", "PUT, /api/v1/providers/me/logo"})
    void aRequestForAccountServiceGoesToTheCopyThatStillRuns(String method, String path) {
        stopped.stop();
        String body = method.equals("GET") ? null : "x".repeat(200_000); // a logo is far larger than a sign-in may be

        assertThat(statusesOf(10, HttpMethod.valueOf(method), path, body)).containsOnly(HttpStatus.OK);

        assertThat(running.received().stream().filter(request -> request.path().equals(path))).hasSize(10)
                .allSatisfy(request -> assertThat(request.bodyLength()).isEqualTo(body == null ? 0 : body.length()));
    }

    /** Checking a session changes nothing, so a copy that breaks off can be passed over as well. */
    @Test
    void aSessionCheckThatBreaksOffGoesToTheOtherCopy() throws Exception {
        try (var breaksOff = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            register(copyAt(breaksOff));
            closesEveryConnection(breaksOff);

            assertThat(statusesOf(4, HttpMethod.GET, "/api/v1/branches", null)).containsOnly(HttpStatus.OK);
        }
    }

    /** The first copy may have used up the refresh token already. */
    @Test
    void aRefreshThatBreaksOffIsNotSentToTheOtherCopy() throws Exception {
        try (var breaksOff = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            register(copyAt(breaksOff));
            closesEveryConnection(breaksOff);

            assertThat(statusesOf(4, HttpMethod.POST, "/api/v1/auth/refresh", "{}")).filteredOn(HttpStatus.OK::equals)
                    .hasSize(2);
        }
        assertThat(running.received()).hasSize(2);
    }

    /** A killed container accepts nothing and refuses nothing, so connecting to it has to end early. */
    @Test
    void aCopyThatSwallowsConnectionsLeavesTimeForTheOtherOne() throws Exception {
        try (var swallows = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var one = SocketChannel.open(); var two = SocketChannel.open()) {
            // Nobody accepts these two, so the queue is full and further connections wait. On macOS the second one
            // already waits, so neither may block the test.
            for (var waiting : List.of(one, two)) {
                waiting.configureBlocking(false);
                waiting.connect(swallows.getLocalSocketAddress());
            }
            register(copyAt(swallows));
            assertThat(statusesOf(4, HttpMethod.GET, "/api/v1/branches", null)).containsOnly(HttpStatus.OK);
        }
        assertThat(running.received()).hasSize(4);
    }

    @Test
    void everyCopyStoppedGives503() {
        stopped.stop();
        running.stop();

        for (var response : List.of(send(HttpMethod.GET, "/api/v1/branches", null),
                send(HttpMethod.POST, "/api/v1/auth/refresh", "{}"))) {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("5");
            assertThat(response.getBody()).contains("TEMPORARILY_UNAVAILABLE");
        }
        assertThat(room.received()).isEmpty();
    }

    private static void closesEveryConnection(ServerSocket server) {
        CompletableFuture.runAsync(() -> {
            while (!server.isClosed()) {
                try (var connection = server.accept()) {
                    connection.getInputStream().read(new byte[8192]);
                } catch (IOException closed) {
                    // the test is over, or the gateway went away first
                }
            }
        });
    }

    private List<HttpStatus> statusesOf(int times, HttpMethod method, String path, String body) {
        var statuses = new ArrayList<HttpStatus>();
        for (int i = 0; i < times; i++) {
            statuses.add(HttpStatus.valueOf(send(method, path, body).getStatusCode().value()));
        }
        return statuses;
    }

    private ResponseEntity<String> send(HttpMethod method, String path, String body) {
        var headers = new HttpHeaders();
        headers.set("Authorization", "Bearer good-token");
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private static DefaultServiceInstance copyAt(ServerSocket server) {
        return new DefaultServiceInstance("127.0.0.1:" + server.getLocalPort(), "account-service", "127.0.0.1",
                server.getLocalPort(), false);
    }

    private static DefaultServiceInstance instance(StubService stub) {
        var address = URI.create(stub.uri());
        return new DefaultServiceInstance(stub.uri(), "service", address.getHost(), address.getPort(), false);
    }
}
