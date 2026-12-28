package com.roomscanner.pp.gateway.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.handler.timeout.ReadTimeoutException;
import io.netty.handler.timeout.WriteTimeoutException;
import java.net.ConnectException;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "pp.gateway.retry-after-seconds=7",
        // the first route has no instance behind lb://, the second points at port 59999, where nothing should listen
        "spring.cloud.gateway.server.webflux.routes[0].id=no-instance",
        "spring.cloud.gateway.server.webflux.routes[0].uri=lb://missing-service",
        "spring.cloud.gateway.server.webflux.routes[0].predicates[0]=Path=/api/v1/missing/**",
        "spring.cloud.gateway.server.webflux.routes[0].metadata.public=true",
        "spring.cloud.gateway.server.webflux.routes[1].id=refused",
        "spring.cloud.gateway.server.webflux.routes[1].uri=http://127.0.0.1:59999",
        "spring.cloud.gateway.server.webflux.routes[1].predicates[0]=Path=/api/v1/refused/**",
        "spring.cloud.gateway.server.webflux.routes[1].metadata.public=true"})
class ServiceUnavailableTest {

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private ServiceUnavailableHandler handler;

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void noInstanceGivesA503WithRetryAfterAndTheContractError() throws Exception {
        ResponseEntity<String> response = rest.getForEntity("/api/v1/missing/x", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("7");
        assertThat(response.getHeaders().getContentType().toString()).startsWith("application/json");
        // the exact shape: { "error": { "code", "message", "retryable" } }, nothing else
        JsonNode body = json.readTree(response.getBody());
        assertThat(body.fieldNames()).toIterable().containsExactly("error");
        assertThat(body.get("error").fieldNames()).toIterable().containsExactly("code", "message", "retryable");
        assertThat(body.at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(body.at("/error/retryable").asBoolean()).isTrue();
        assertThat(body.at("/error/message").asText()).isNotBlank();
    }

    @Test
    void aRefusedConnectionGivesTheSame503() throws Exception {
        ResponseEntity<String> response = rest.getForEntity("/api/v1/refused/x", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("7");
        assertThat(json.readTree(response.getBody()).at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
    }

    @Test
    void aPathNoRouteMatchesStaysA404() {
        ResponseEntity<String> response = rest.getForEntity("/api/v1/nothing-here", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().containsKey("Retry-After")).isFalse();
    }

    /** While the request was still being written, or while waiting for the answer. */
    @Test
    void bothTimeoutsOfAServiceGiveA504() {
        for (var timeout : List.of(WriteTimeoutException.INSTANCE, ReadTimeoutException.INSTANCE)) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/photos"));

            handler.handle(exchange, timeout).block();

            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        }
    }

    @Test
    void onlyAnUnreachableServiceCountsAsUnavailable() {
        assertThat(ServiceUnavailableHandler.isUnreachable(new RuntimeException(new ConnectException("refused")))).isTrue();
        // a timeout may have reached the service already, so the caller must not be told to resend
        assertThat(ServiceUnavailableHandler.isUnreachable(new TimeoutException("slow"))).isFalse();
        assertThat(ServiceUnavailableHandler.isUnreachable(new IllegalStateException("bug"))).isFalse();
    }
}
