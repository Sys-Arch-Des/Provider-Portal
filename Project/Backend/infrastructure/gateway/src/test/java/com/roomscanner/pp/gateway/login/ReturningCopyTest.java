package com.roomscanner.pp.gateway.login;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * #294: after an outage of every copy, sign-in works again soon after a copy registers, also at a new address, as when
 * its container is created again. A stub plays discovery, so this covers how often the gateway asks for the list and
 * how long it keeps it, both with the settings of application.yml.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.register-with-eureka=false",
        "eureka.client.disable-delta=true",  // the stub only knows the whole list
        "pp.gateway.rate-limit.sign-in=1000"})
class ReturningCopyTest {

    private static final Duration SOON = Duration.ofSeconds(15);

    private static final AtomicInteger asked = new AtomicInteger();
    /** Holds a port that refuses connections, because nothing listens on it. No other program can take it meanwhile. */
    private static final Socket gone = bound();
    private static volatile int registeredPort = gone.getLocalPort();

    private static final DisposableServer copy = HttpServer.create().host("127.0.0.1").port(0)
            .handle((request, response) -> request.receive().then()
                    .thenEmpty(response.header("Content-Type", "application/json").sendString(Mono.just("{}")).then()))
            .bindNow();
    private static final DisposableServer discovery = HttpServer.create().host("127.0.0.1").port(0)
            .handle((request, response) -> {
                asked.incrementAndGet();
                return response.header("Content-Type", "application/json").sendString(Mono.just(list(registeredPort)));
            })
            .bindNow();

    @DynamicPropertySource
    static void discovery(DynamicPropertyRegistry registry) {
        registry.add("eureka.client.service-url.defaultZone", () -> "http://127.0.0.1:" + discovery.port() + "/eureka");
    }

    @AfterAll
    static void stop() throws IOException {
        gone.close();
        copy.disposeNow();
        discovery.disposeNow();
    }

    @Test
    void signInWorksAgainSoonAfterACopyRegisters(@Autowired TestRestTemplate rest) throws InterruptedException {
        // The default Apache client would wait for Retry-After and send a refused request again.
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        // Start right after the gateway asked, so the whole wait until it asks again counts.
        int before = asked.get();
        while (asked.get() == before) {
            Thread.sleep(50);
        }
        assertThat(signIn(rest)).as("the only registered copy is gone").isEqualTo(503);

        registeredPort = copy.port();
        long deadline = System.nanoTime() + SOON.toNanos();
        int answer = signIn(rest);
        while (answer != 200 && System.nanoTime() < deadline) {
            Thread.sleep(250);
            answer = signIn(rest);
        }

        assertThat(answer).as("sign-in within %s of the registration", SOON).isEqualTo(200);
    }

    private static int signIn(TestRestTemplate rest) {
        return rest.postForEntity("/api/v1/auth/login", "{}", String.class).getStatusCode().value();
    }

    private static String list(int port) {
        return """
                {"applications":{"versions__delta":"1","apps__hashcode":"","application":[{"name":"ACCOUNT-SERVICE",
                "instance":[{"instanceId":"copy:%1$d","app":"ACCOUNT-SERVICE","hostName":"127.0.0.1",
                "ipAddr":"127.0.0.1","vipAddress":"account-service","status":"UP","port":{"$":%1$d,"@enabled":"true"},
                "dataCenterInfo":{"@class":"com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo","name":"MyOwn"}}]}]}}
                """.formatted(port);
    }

    private static Socket bound() {
        try {
            var socket = new Socket();
            socket.bind(new InetSocketAddress("127.0.0.1", 0));
            return socket;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
