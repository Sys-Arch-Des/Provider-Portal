package com.roomscanner.pp.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.gateway.security.StubService;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The decision for a Redis outage: the portal stays open without limits. This Redis accepts and never answers. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "pp.gateway.rate-limit.provider=1",
        "pp.gateway.rate-limit.address=1",
        "pp.gateway.rate-limit.sign-in=1"})
class RedisDownTest {

    private static final StubService account = new StubService();
    private static final StubService room = new StubService();
    private static final ServerSocket silentRedis = listen();

    @Autowired
    private TestRestTemplate rest;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.account-service[0].uri", account::uri);
        registry.add("spring.cloud.discovery.client.simple.instances.room-service[0].uri", room::uri);
        registry.add("pp.gateway.rate-limit.redis.host", () -> "127.0.0.1");
        registry.add("pp.gateway.rate-limit.redis.port", silentRedis::getLocalPort);
    }

    @AfterAll
    static void stop() throws IOException {
        account.stop();
        room.stop();
        silentRedis.close();
    }

    @Test
    void everyRequestIsAnsweredAndTheGatewayStaysHealthy() {
        account.answer(200, "{\"accountId\":\"22222222-2222-2222-2222-222222222222\"}");
        long start = System.nanoTime();

        for (int i = 0; i < 10; i++) {
            assertThat(send(HttpMethod.POST, "/api/v1/auth/login").value()).isEqualTo(200);
            assertThat(send(HttpMethod.GET, "/api/v1/reference/countries").value()).isEqualTo(200);
            assertThat(send(HttpMethod.GET, "/api/v1/branches").value()).isEqualTo(200);
        }

        // 40 looks at Redis. If each of them waited its 250 ms, that would be 10 seconds.
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(send(HttpMethod.GET, "/actuator/health").value()).isEqualTo(200);
    }

    private HttpStatusCode send(HttpMethod method, String path) {
        var headers = new HttpHeaders();
        headers.setBearerAuth("good-token");
        return rest.exchange(path, method, new HttpEntity<>("{}", headers), String.class).getStatusCode();
    }

    private static ServerSocket listen() {
        try {
            return new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
