package com.roomscanner.pp.gateway.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.gateway.GatewayProperties;
import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

class TooManyRequestsTest {

    private final ErrorResponses errors =
            new ErrorResponses(new ObjectMapper(), new GatewayProperties(5, Duration.ofSeconds(2), Duration.ofSeconds(35)));

    /** Rounded down, a caller that obeys the header would come back too early. */
    @ParameterizedTest
    @CsvSource({"0, 1", "1, 1", "1000, 1", "1001, 2", "60000, 60"})
    void retryAfterIsNeverBeforeTheEndOfTheWindow(long millisLeft, String seconds) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/"));

        errors.tooManyRequests(exchange, Duration.ofMillis(millisLeft)).block();

        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(429);
        assertThat(exchange.getResponse().getHeaders().getFirst("Retry-After")).isEqualTo(seconds);
    }
}
