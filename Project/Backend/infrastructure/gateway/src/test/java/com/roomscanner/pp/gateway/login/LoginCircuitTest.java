package com.roomscanner.pp.gateway.login;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.channel.ConnectTimeoutException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.discovery.simple.reactive.SimpleReactiveDiscoveryProperties;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.bean.override.convention.TestBean;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * PP-LOGIN-U06, BE-U08: the real gateway with two stub copies of Account Service and a clock the test moves.
 * Every test starts its own copies at new addresses, so no circuit is left open by the one before.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.cloud.loadbalancer.cache.enabled=false",
        "pp.gateway.login-circuit.failures=3",
        "pp.gateway.login-circuit.open-for=10s",
        "pp.gateway.login-circuit.response-timeout=400ms"})
class LoginCircuitTest {

    private static final String LOGIN = "/api/v1/auth/login";
    private static final String CREDENTIALS = "{\"identifier\":\"linh@example.test\",\"password\":\"Secret-123\"}";
    private static final String REJECTED = "{\"error\":{\"code\":\"SIGN_IN_REJECTED\",\"message\":\"x\",\"retryable\":false}}";
    private static final String STORE_DOWN = "{\"error\":{\"code\":\"TEMPORARILY_UNAVAILABLE\",\"message\":\"x\",\"retryable\":true}}";

    private final Stub first = new Stub();
    private final Stub second = new Stub();

    @TestBean
    private Clock clock;

    @LocalServerPort
    private int port;

    private final TestRestTemplate rest;
    private final ObjectMapper json = new ObjectMapper();

    /** The JDK client, because the default Apache one waits for Retry-After and sends a refused request again. */
    LoginCircuitTest(@Autowired TestRestTemplate rest) {
        this.rest = rest;
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    static Clock clock() {
        return new MutableClock();
    }

    @BeforeEach
    void registerBothCopies(@Autowired SimpleReactiveDiscoveryProperties discovery) {
        discovery.setInstances(Map.of("account-service", List.of(first.instance(), second.instance())));
    }

    @AfterEach
    void stop() {
        first.stop();
        second.stop();
    }

    @Test
    void aSignInReachesAccountServiceUnchangedAndTheCopiesTakeTurns() {
        first.answer(200, "{\"accessToken\":\"a\"}");
        second.answer(200, "{\"accessToken\":\"a\"}");

        for (int i = 0; i < 4; i++) {
            var response = signIn();
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody()).isEqualTo("{\"accessToken\":\"a\"}");
        }

        assertThat(first.received).containsExactly(CREDENTIALS, CREDENTIALS);
        assertThat(second.received).containsExactly(CREDENTIALS, CREDENTIALS);
    }

    @Test
    void wrongPasswordsNeverOpenACircuit() {
        first.answer(401, REJECTED);
        second.answer(401, REJECTED);

        for (int i = 0; i < 10; i++) {
            var response = signIn();
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getBody()).isEqualTo(REJECTED);
        }

        assertThat(first.received.size() + second.received.size()).isEqualTo(10);
    }

    /** Account Service answers 503 for one shard or one account being moved. Other accounts can still sign in there. */
    @Test
    void anAnswerThatAStoreIsDownNeverOpensACircuit() {
        first.answer(503, STORE_DOWN);
        second.answer(503, STORE_DOWN);

        for (int i = 0; i < 10; i++) {
            assertThat(signIn().getBody()).isEqualTo(STORE_DOWN);
        }

        assertThat(first.received.size() + second.received.size()).isEqualTo(10);
    }

    @Test
    void whenEveryCopyHangsTheCircuitsOpenAndSignInFailsFastWithA503() throws Exception {
        first.hang();
        second.hang();
        for (int i = 0; i < 6; i++) {
            assertUnavailable(signIn());
        }

        long start = System.nanoTime();
        for (int i = 0; i < 5; i++) {
            assertUnavailable(signIn());
        }

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(400));
        assertThat(first.received).hasSize(3);
        assertThat(second.received).hasSize(3);
    }

    @Test
    void anAnswerInBetweenStartsTheCountAgain() {
        second.stop();
        for (int round = 0; round < 3; round++) {
            first.hang();
            signIn();
            signIn();
            first.answer(401, REJECTED);
            assertThat(signIn().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
    }

    @Test
    void aStoppedCopyCostsNobodyASignInAndIsSkippedUntilAProbeSucceeds() {
        first.stop();
        for (int i = 0; i < 8; i++) {
            assertThat(signIn().getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(second.received).hasSize(8).containsOnly(CREDENTIALS);

        // back, but its circuit is still open
        first.start();
        signInTimes(4);
        assertThat(first.received).isEmpty();

        advance(Duration.ofSeconds(11));
        signInTimes(4);
        assertThat(first.received).hasSizeBetween(2, 3);
    }

    /** The first copy may have counted a wrong password already. Sending it again would count one mistake twice. */
    @Test
    void aSignInThatGotNoAnswerIsNotSentToAnotherCopy() {
        first.hang();

        var statuses = List.of(signIn().getStatusCode(), signIn().getStatusCode()); // the copies take turns

        assertThat(statuses).containsExactlyInAnyOrder(HttpStatus.SERVICE_UNAVAILABLE, HttpStatus.OK);
        assertThat(first.received).hasSize(1);
        assertThat(second.received).hasSize(1);
    }

    @Test
    void afterTheWaitOneProbeDecidesWhetherServiceResumes() throws Exception {
        openBothCircuitsByStopping();

        advance(Duration.ofSeconds(9));
        assertUnavailable(signIn());

        // still down: the probes fail and the wait starts again
        advance(Duration.ofSeconds(2));
        assertUnavailable(signIn());
        first.start();
        second.start();
        assertUnavailable(signIn());

        advance(Duration.ofSeconds(11));
        signInTimes(6);
        assertThat(first.received).hasSize(3);
        assertThat(second.received).hasSize(3);
    }

    @Test
    void onlyOneSignInAtATimeProbesACopy() {
        second.stop();
        first.hang();
        signInTimes(HttpStatus.SERVICE_UNAVAILABLE, 6);
        first.received.clear();
        advance(Duration.ofSeconds(11));

        var statuses = IntStream.range(0, 5).parallel().mapToObj(i -> signIn().getStatusCode()).toList();

        assertThat(statuses).containsOnly(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(first.received).hasSize(1);
    }

    /** A probe whose browser goes away says nothing about the copy, so the next sign-in must be allowed to probe. */
    @Test
    void aProbeTheBrowserAbandonsDoesNotBlockTheNextOne() throws Exception {
        second.stop();
        first.hang();
        signInTimes(HttpStatus.SERVICE_UNAVAILABLE, 6);
        first.received.clear();
        advance(Duration.ofSeconds(11));

        try (var browser = new Socket("127.0.0.1", port)) {
            send(browser, CREDENTIALS.length(), CREDENTIALS);
            await(() -> first.received.size() == 1);
        }
        first.answer(200, "{}");

        await(() -> signIn().getStatusCode() == HttpStatus.OK);
    }

    /** An answer that is not HTTP does not decide the probe, so the next sign-in must be allowed to probe. */
    @Test
    void aProbeThatEndsInAnotherErrorDoesNotBlockTheNextOne() throws Exception {
        openBothCircuitsByStopping();
        advance(Duration.ofSeconds(11));

        try (var notHttp = new ServerSocket(first.port, 1, InetAddress.getByName("127.0.0.1"))) {
            var answered = CompletableFuture.runAsync(() -> answerOnce(notHttp, "not HTTP\r\n\r\n"));
            assertThat(signIn().getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(answered).succeedsWithin(Duration.ofSeconds(5));
        }
        first.start();

        assertThat(signIn().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(first.received).hasSize(1);
    }

    /** Reads the whole sign-in first. Closing earlier would break the connection, which counts as no answer. */
    private static void answerOnce(ServerSocket server, String answer) {
        try (var connection = server.accept()) {
            var in = connection.getInputStream();
            var request = new StringBuilder();
            while (request.indexOf(CREDENTIALS) < 0) {
                int next = in.read();
                assertThat(next).as("the sign-in ended early").isNotNegative();
                request.append((char) next);
            }
            connection.getOutputStream().write(answer.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Otherwise three unfinished uploads by a stranger would stop sign-in for everyone. */
    @Test
    void aBrowserThatNeverFinishesSendingDoesNotCountAgainstACopy() throws Exception {
        for (int i = 0; i < 6; i++) {
            try (var browser = new Socket("127.0.0.1", port)) {
                send(browser, 1000, "{\"identifier\":");
                Thread.sleep(500); // longer than the response timeout
            }
        }

        assertThat(first.received).isEmpty();
        assertThat(second.received).isEmpty();
        signInTimes(4);
        assertThat(first.received).hasSize(2);
        assertThat(second.received).hasSize(2);
    }

    @Test
    void aBodyFarLargerThanAnySignInIsRefused() throws Exception {
        var response = signIn("x".repeat(100_000));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        JsonNode body = json.readTree(response.getBody());
        assertThat(body.fieldNames()).toIterable().containsExactly("error");
        assertThat(body.at("/error/code").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(body.at("/error/retryable").asBoolean(true)).isFalse();
        assertThat(first.received).isEmpty();
        assertThat(second.received).isEmpty();
    }

    /** A container that was killed refuses nothing: connecting to its address ends in one of the other two. */
    @Test
    void onlyASignInThatNeverConnectedMayGoToAnotherCopy(@Autowired HttpClientProperties http) {
        assertThat(LoginCircuitFilter.neverConnected(new ConnectException("refused"))).isTrue();
        assertThat(LoginCircuitFilter.neverConnected(new ConnectTimeoutException("timed out"))).isTrue();
        assertThat(LoginCircuitFilter.neverConnected(new NoRouteToHostException("gone"))).isTrue();
        assertThat(LoginCircuitFilter.neverConnected(new TimeoutException("no answer"))).isFalse();
        assertThat(LoginCircuitFilter.neverConnected(new IOException("connection reset"))).isFalse();
        // has to end well before the 5 seconds for an answer, or a dead address looks like a slow copy
        assertThat(http.getConnectTimeout()).isEqualTo(2_000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/auth/refresh", "/api/v1/auth/logout", "/api/account/register"})
    void anOpenCircuitOnlyStopsSignIn(String path) {
        openBothCircuitsByStopping();
        first.start();
        second.start();

        assertThat(signIn().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(post(path, "{}").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private void openBothCircuitsByStopping() {
        first.stop();
        second.stop();
        signInTimes(HttpStatus.SERVICE_UNAVAILABLE, 3);
    }

    private void advance(Duration step) {
        ((MutableClock) clock).advance(step);
    }

    private void signInTimes(int times) {
        signInTimes(HttpStatus.OK, times);
    }

    private void signInTimes(HttpStatus expected, int times) {
        for (int i = 0; i < times; i++) {
            assertThat(signIn().getStatusCode()).isEqualTo(expected);
        }
    }

    private ResponseEntity<String> signIn() {
        return signIn(CREDENTIALS);
    }

    private ResponseEntity<String> signIn(String body) {
        return post(LOGIN, body);
    }

    private ResponseEntity<String> post(String path, String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.postForEntity(path, new HttpEntity<>(body, headers), String.class);
    }

    private static void send(Socket browser, int contentLength, String body) throws IOException {
        browser.getOutputStream().write(("POST " + LOGIN + " HTTP/1.1\r\nHost: localhost\r\n"
                + "Content-Type: application/json\r\nContent-Length: " + contentLength + "\r\n\r\n" + body)
                .getBytes(StandardCharsets.UTF_8));
        browser.getOutputStream().flush();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("gave up waiting").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private void assertUnavailable(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("10"); // as long as a circuit stays open
        JsonNode error = json.readTree(response.getBody()).get("error");
        assertThat(error.get("code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(error.get("retryable").asBoolean()).isTrue();
    }

    /** One copy of Account Service. It keeps its port when it is stopped and started again. */
    private static final class Stub {
        private final List<String> received = new CopyOnWriteArrayList<>();
        private volatile Mono<Void> delay = Mono.empty();
        private volatile int status = 200;
        private volatile String body = "{}";
        private int port;
        private DisposableServer server;

        Stub() {
            start();
        }

        void start() {
            if (server == null) {
                server = HttpServer.create().host("127.0.0.1").port(port)
                        .handle((request, response) -> request.receive().aggregate().asString().defaultIfEmpty("")
                                .doOnNext(received::add)
                                .then(Mono.defer(() -> delay))
                                .then(Mono.defer(() -> response.status(status).header("Content-Type", "application/json")
                                        .sendString(Mono.just(body)).then())))
                        .bindNow();
                port = server.port();
            }
        }

        void stop() {
            if (server != null) {
                server.disposeNow();
                server = null;
            }
        }

        DefaultServiceInstance instance() {
            return new DefaultServiceInstance("127.0.0.1:" + port, "account-service", "127.0.0.1", port, false);
        }

        void answer(int status, String body) {
            received.clear();
            delay = Mono.empty();
            this.status = status;
            this.body = body;
        }

        void hang() {
            delay = Mono.never();
        }
    }
}
