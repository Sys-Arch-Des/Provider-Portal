package com.roomscanner.pp.gateway.copies;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.gateway.security.StubService;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

/** PP-BOOK-U01: two copies of Booking Service are registered and one of them is gone (#281). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.cloud.loadbalancer.cache.enabled=false"})
class StoppedBookingCopyTest {

    private static final String APPROVE = "/api/v1/bookings/33333333-3333-3333-3333-333333333333/approve";

    private final StubService stopped = new StubService();
    private final StubService running = new StubService();
    private final StubService account = new StubService();
    private final TestRestTemplate rest;

    @Autowired
    private SimpleReactiveDiscoveryProperties discovery;

    /** The JDK client, because the default Apache one waits for Retry-After and sends a refused request again. */
    StoppedBookingCopyTest(@Autowired TestRestTemplate rest) {
        this.rest = rest;
        var http = new JdkClientHttpRequestFactory();
        http.setReadTimeout(Duration.ofSeconds(10)); // a request that hangs fails its test
        rest.getRestTemplate().setRequestFactory(http);
    }

    @BeforeEach
    void registerTheCopies() {
        account.answer(200, "{\"accountId\":\"22222222-2222-2222-2222-222222222222\"}");
        register(portOf(stopped));
    }

    @AfterEach
    void stop() {
        stopped.stop();
        running.stop();
        account.stop();
    }

    @Test
    void bothCopiesTakeTurns() {
        assertThat(approveTimes(10)).containsOnly(HttpStatus.OK);

        assertThat(stopped.received()).hasSize(5);
        assertThat(running.received()).hasSize(5);
    }

    @Test
    void anApprovalGoesWholeToTheCopyThatStillRuns() {
        stopped.stop();

        assertThat(approveTimes(10)).containsOnly(HttpStatus.OK);

        assertThat(running.received()).hasSize(10).allSatisfy(request -> {
            assertThat(request.path()).isEqualTo(APPROVE);
            assertThat(request.bodyLength()).isEqualTo(200_000);
            assertThat(request.headers().get("X-Provider-Id")).isEqualTo("22222222-2222-2222-2222-222222222222");
        });
    }

    /** A killed container accepts nothing and refuses nothing. */
    @Test
    void aCopyThatAcceptsNoConnectionIsPassedOver() throws Exception {
        try (var swallows = localServer(1);
             var one = SocketChannel.open(swallows.getLocalSocketAddress()); var two = SocketChannel.open()) {
            // Nobody accepts these two, so the queue is full and further connections wait. On macOS the second one
            // already waits, so it must not block the test.
            two.configureBlocking(false);
            two.connect(swallows.getLocalSocketAddress());
            register(swallows.getLocalPort());

            assertThat(approveTimes(4)).containsOnly(HttpStatus.OK);
        }
        assertThat(running.received()).hasSize(4);
    }

    /** The first copy may have approved the booking already. */
    @Test
    void anApprovalThatReachedACopyIsNotSentToTheOtherOne() throws Exception {
        var reached = new AtomicInteger();
        try (var breaksOff = localServer(50)) {
            register(breaksOff.getLocalPort());
            breaksOffAfterTheRequest(breaksOff, reached);

            assertThat(approveTimes(4)).filteredOn(HttpStatus.OK::equals).hasSize(2);
        }
        assertThat(reached).hasValue(2);
        assertThat(running.received()).hasSize(2);
    }

    @Test
    void noCopyLeftGives503() {
        stopped.stop();
        running.stop();
        assertUnavailable(approve());

        discovery.setInstances(Map.of("account-service", List.of(copy("account-service", portOf(account)))));
        assertUnavailable(approve());
    }

    private static void assertUnavailable(ResponseEntity<String> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("5");
        assertThat(response.getBody()).contains("TEMPORARILY_UNAVAILABLE");
    }

    private static ServerSocket localServer(int backlog) throws IOException {
        return new ServerSocket(0, backlog, InetAddress.getByName("127.0.0.1"));
    }

    private static void breaksOffAfterTheRequest(ServerSocket server, AtomicInteger reached) {
        CompletableFuture.runAsync(() -> {
            while (!server.isClosed()) {
                try (var connection = server.accept()) {
                    if (connection.getInputStream().read(new byte[8192]) > 0) {
                        reached.incrementAndGet();
                    }
                } catch (IOException closed) {
                    // the test is over, or the gateway went away first
                }
            }
        });
    }

    private List<HttpStatus> approveTimes(int times) {
        return IntStream.range(0, times)
                .mapToObj(i -> HttpStatus.valueOf(approve().getStatusCode().value())).toList();
    }

    private ResponseEntity<String> approve() {
        var headers = new HttpHeaders();
        headers.setBearerAuth("good-token");
        return rest.exchange(APPROVE, HttpMethod.POST, new HttpEntity<>("x".repeat(200_000), headers), String.class);
    }

    private void register(int firstPort) {
        discovery.setInstances(Map.of("account-service", List.of(copy("account-service", portOf(account))),
                "booking-service", List.of(copy("booking-service", firstPort), copy("booking-service", portOf(running)))));
    }

    private static int portOf(StubService stub) {
        return URI.create(stub.uri()).getPort();
    }

    private static DefaultServiceInstance copy(String service, int port) {
        return new DefaultServiceInstance("127.0.0.1:" + port, service, "127.0.0.1", port, false);
    }
}
