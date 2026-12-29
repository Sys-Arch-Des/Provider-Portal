package com.roomscanner.pp.gateway.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** A service that takes a request and never answers it must not keep the caller waiting (#308, point 20). */
@Timeout(5) // without the limit, these requests never end
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "pp.gateway.response-timeout=600ms"})
class ResponseLimitTest {

    private static final DisposableServer service = HttpServer.create().host("127.0.0.1").port(0)
            .route(routes -> routes
                    .route(request -> request.uri().startsWith("/slow/hangs"),
                            (request, response) -> request.receive().then(Mono.never()))
                    .route(request -> request.uri().startsWith("/slow/upload"),
                            (request, response) -> response.sendString(
                                    request.receive().aggregate().asString().map(body -> "got " + body.length()))))
            .bindNow();
    /** Reads only what a test reads from it. */
    private static final ServerSocket byHand = listen();
    private static final int SOCKET_LIMIT = 4_000; // @Timeout does not interrupt a socket
    private static final int PHOTO = 10_000_000; // the largest photo Room Service takes, more than the network buffers hold

    @LocalServerPort
    private int port;

    private final TestRestTemplate rest;
    private final ObjectMapper json = new ObjectMapper();

    /** The JDK client, because the default Apache one sends some failed requests again. */
    ResponseLimitTest(@Autowired TestRestTemplate rest) {
        this.rest = rest;
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @DynamicPropertySource
    static void route(DynamicPropertyRegistry registry) {
        addRoute(registry, 0, "slow", service.port());
        addRoute(registry, 1, "by-hand", byHand.getLocalPort());
    }

    private static void addRoute(DynamicPropertyRegistry registry, int index, String name, int port) {
        String route = "spring.cloud.gateway.server.webflux.routes[" + index + "].";
        registry.add(route + "id", () -> name);
        registry.add(route + "uri", () -> "http://127.0.0.1:" + port);
        registry.add(route + "predicates[0]", () -> "Path=/" + name + "/**");
        registry.add(route + "metadata.public", () -> "true");
    }

    @AfterAll
    static void stop() throws IOException {
        service.disposeNow();
        byHand.close();
    }

    /** The service may have done what it was asked, so only a request that is safe to repeat is called retryable. */
    @ParameterizedTest
    @CsvSource({"GET, false, true", "POST, false, false", "PUT, false, false", "DELETE, false, false", "POST, true, true"})
    void aServiceThatHangsGivesA504(String method, boolean idempotencyKey, boolean retryable) throws Exception {
        var headers = new HttpHeaders();
        if (idempotencyKey) headers.set("Idempotency-Key", "11111111-1111-1111-1111-111111111111");

        var response = rest.exchange("/slow/hangs", HttpMethod.valueOf(method),
                new HttpEntity<>(method.equals("GET") ? null : "{}", headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        JsonNode error = json.readTree(response.getBody()).get("error");
        assertThat(error.fieldNames()).toIterable().containsExactly("code", "message", "retryable");
        assertThat(error.get("code").asText()).isEqualTo("GATEWAY_TIMEOUT");
        assertThat(error.get("retryable").asBoolean()).isEqualTo(retryable);
        assertThat(error.get("message").asText()).isNotBlank();
    }

    /** A photo on a slow connection takes longer than any service may. That time is not the service's. */
    @Test
    void aSlowUploadIsNotCutOff() throws Exception {
        try (var browser = new Socket("127.0.0.1", port)) {
            write(browser, "POST /slow/upload HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nContent-Length: 40\r\n\r\n");
            for (int i = 0; i < 8; i++) {
                write(browser, "12345");
                Thread.sleep(200); // 1.6 seconds in all
            }
            assertThat(new String(browser.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .startsWith("HTTP/1.1 200").contains("got 40");
        }
    }

    /** A service that hangs reads nothing, so the gateway never finishes writing the photo. */
    @Test
    void aLargeUploadToAServiceThatHangsEnds() throws Exception {
        try (var browser = new Socket("127.0.0.1", port)) {
            sendPhoto(browser);
            try (var ignored = byHand.accept()) {
                assertThat(answer(browser)).startsWith("HTTP/1.1 504").contains("GATEWAY_TIMEOUT");
            } catch (SocketException reset) {
                // The gateway closes while the browser still sends. Some systems then drop the answer.
            }
        }
    }

    /** The limit is for each write, not for the whole photo. */
    @Test
    void aServiceThatReadsALargeUploadSlowlyIsNotCutOff() throws Exception {
        try (var browser = new Socket("127.0.0.1", port)) {
            sendPhoto(browser);
            try (var connection = byHand.accept()) {
                var in = connection.getInputStream();
                skipHeaders(in);
                for (int i = 0; i < 5; i++) {
                    Thread.sleep(200); // 1 second in all, while the gateway still has part of the photo to write
                    assertThat(in.readNBytes(PHOTO / 10)).hasSize(PHOTO / 10);
                }
                assertThat(in.readNBytes(PHOTO / 2)).hasSize(PHOTO / 2);
                write(connection, "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n");
                assertThat(answer(browser)).startsWith("HTTP/1.1 200");
            }
        }
    }

    /** Rating Service waits up to 30 seconds for CP (D1), and its own answer has to arrive first. */
    @Test
    void theDefaultLimitIsLongerThanAnyServiceTakes() throws Exception {
        var settings = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml")).getFirst();

        assertThat(DurationStyle.detectAndParse(String.valueOf(settings.getProperty("pp.gateway.response-timeout"))))
                .isGreaterThan(Duration.ofSeconds(30));
    }

    private static ServerSocket listen() {
        try {
            var socket = new ServerSocket();
            socket.setReceiveBufferSize(65_536); // a larger one would hide how far the service has read
            socket.setSoTimeout(SOCKET_LIMIT);
            socket.bind(new InetSocketAddress("127.0.0.1", 0));
            return socket;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Sends in the background, because the gateway stops reading when the service does. */
    private static void sendPhoto(Socket browser) {
        CompletableFuture.runAsync(() -> {
            try {
                write(browser, "POST /by-hand/photo HTTP/1.1\r\nHost: localhost\r\nContent-Length: " + PHOTO + "\r\n\r\n");
                browser.getOutputStream().write(new byte[PHOTO]);
            } catch (IOException closed) {
                // the gateway gave up
            }
        });
    }

    private static void skipHeaders(InputStream in) throws IOException {
        for (String end = ""; !end.equals("\r\n\r\n"); ) {
            String next = end + (char) in.read();
            end = next.substring(Math.max(0, next.length() - 4));
        }
    }

    private static String answer(Socket browser) throws IOException {
        browser.setSoTimeout(SOCKET_LIMIT);
        byte[] answer = new byte[1000];
        int length = browser.getInputStream().read(answer);
        return new String(answer, 0, Math.max(0, length), StandardCharsets.UTF_8);
    }

    private static void write(Socket browser, String text) throws IOException {
        browser.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
        browser.getOutputStream().flush();
    }
}
