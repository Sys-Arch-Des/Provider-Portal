package com.roomscanner.pp.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "EUREKA_USERNAME=pp-test", "EUREKA_PASSWORD=pp-test-secret",
        // a failing request returns its stack trace, which the dashboard assertion prints
        "server.error.include-stacktrace=always", "server.error.include-message=always",
        "server.error.include-exception=true"})
class DiscoveryAuthTest {

    private static final String INSTANCE = """
            {"instance":{"instanceId":"test-service:1","hostName":"localhost","app":"TEST-SERVICE",
            "ipAddr":"127.0.0.1","vipAddress":"test-service","status":"UP",
            "port":{"$":8080,"@enabled":"true"},
            "dataCenterInfo":{"@class":"com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo","name":"MyOwn"}}}
            """;

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    // The tests share one server. Without this, the fake instance stays registered and the dashboard test renders it.
    @AfterEach
    void unregisterTheTestInstance() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/eureka/apps/TEST-SERVICE/test-service:1"))
                .header("Authorization", basic("pp-test", "pp-test-secret"))
                .DELETE()
                .build();
        http.send(request, BodyHandlers.discarding());
    }

    @Test
    void registrationWithTheRightCredentialsIsAccepted() throws Exception {
        assertThat(register(basic("pp-test", "pp-test-secret")).statusCode()).isEqualTo(204);
    }

    @Test
    void registrationWithWrongCredentialsIsRejected() throws Exception {
        assertThat(register(basic("pp-test", "wrong")).statusCode()).isEqualTo(401);
    }

    @Test
    void registrationWithoutCredentialsIsRejected() throws Exception {
        assertThat(register(null).statusCode()).isEqualTo(401);
    }

    @Test
    void theDashboardAsksForALogin() throws Exception {
        assertThat(get("/", null).statusCode()).isEqualTo(401);
        HttpResponse<String> dashboard = get("/", basic("pp-test", "pp-test-secret"));
        assertThat(dashboard.statusCode()).as("dashboard response: %s", dashboard.body()).isEqualTo(200);
    }

    @Test
    void theHealthCheckStaysOpen() throws Exception {
        HttpResponse<String> response = get("/actuator/health", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    private HttpResponse<String> register(String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri("/eureka/apps/TEST-SERVICE"))
                .header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(INSTANCE));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http.send(request.build(), BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http.send(request.build(), BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }
}
