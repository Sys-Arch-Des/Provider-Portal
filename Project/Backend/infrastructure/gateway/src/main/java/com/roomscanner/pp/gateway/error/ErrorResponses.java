package com.roomscanner.pp.gateway.error;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.gateway.GatewayProperties;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** The answers the gateway gives itself, when a request does not reach a service. */
@Component
public class ErrorResponses {

    private static final String RETRY_LATER_MESSAGE = "The service is busy or starting. Try again in a few seconds.";
    private static final String TIMED_OUT = "GATEWAY_TIMEOUT";
    private static final String TIMED_OUT_MESSAGE = "The service took too long to answer. Try again.";
    private static final String MAYBE_DONE_MESSAGE =
            "The service took too long to answer. Your change may have been saved, so check before you try again.";
    private static final String TOO_MANY = "TOO_MANY_REQUESTS";
    private static final String TOO_MANY_MESSAGE = "Too many requests. Wait a moment and try again.";
    private static final String BODY_TOO_LARGE_MESSAGE = "The request is too large.";
    // The same code and message as Account Service, so the web app handles an ended session in one way.
    private static final String INVALID_SESSION = "INVALID_SESSION";
    private static final String INVALID_SESSION_MESSAGE = "Your session has ended. Sign in again.";

    private final ObjectMapper json;
    private final GatewayProperties properties;

    ErrorResponses(ObjectMapper json, GatewayProperties properties) {
        this.json = json;
        this.properties = properties;
    }

    /** {@code 503 TEMPORARILY_UNAVAILABLE} with {@code Retry-After}. Only for a request that reached no service. */
    public Mono<Void> unavailable(ServerWebExchange exchange) {
        return unavailable(exchange, Duration.ofSeconds(properties.retryAfterSeconds()));
    }

    /** The same answer, for a caller that knows when a retry can succeed. */
    public Mono<Void> unavailable(ServerWebExchange exchange, Duration retryAfter) {
        exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter.toSeconds()));
        ErrorCode code = ErrorCode.TEMPORARILY_UNAVAILABLE;
        return write(exchange, HttpStatus.SERVICE_UNAVAILABLE, new ErrorBody(code.name(), RETRY_LATER_MESSAGE, code.retryable()));
    }

    /** {@code 401 INVALID_SESSION}: no token, or one that is expired, altered or revoked. */
    public Mono<Void> invalidSession(ServerWebExchange exchange) {
        return write(exchange, HttpStatus.UNAUTHORIZED, new ErrorBody(INVALID_SESSION, INVALID_SESSION_MESSAGE, false));
    }

    /**
     * {@code 504 GATEWAY_TIMEOUT}: the service has the request and may have done what it asked. Only a request that is
     * safe to repeat is called retryable: one that reads, or one with an {@code Idempotency-Key}.
     */
    public Mono<Void> timedOut(ServerWebExchange exchange) {
        var request = exchange.getRequest();
        boolean repeatable = request.getMethod() == HttpMethod.GET || request.getMethod() == HttpMethod.HEAD
                || request.getHeaders().containsKey("Idempotency-Key");
        return write(exchange, HttpStatus.GATEWAY_TIMEOUT,
                new ErrorBody(TIMED_OUT, repeatable ? TIMED_OUT_MESSAGE : MAYBE_DONE_MESSAGE, repeatable));
    }

    /** {@code 429 TOO_MANY_REQUESTS} with {@code Retry-After}: the request reached no service. */
    public Mono<Void> tooManyRequests(ServerWebExchange exchange, Duration retryAfter) {
        long seconds = Math.max(1, retryAfter.plusMillis(999).toSeconds()); // rounded up, or a retry could be too early
        exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, String.valueOf(seconds));
        return write(exchange, HttpStatus.TOO_MANY_REQUESTS, new ErrorBody(TOO_MANY, TOO_MANY_MESSAGE, true));
    }

    /** {@code 413 VALIDATION_ERROR}: the body is larger than the gateway reads. */
    public Mono<Void> bodyTooLarge(ServerWebExchange exchange) {
        ErrorCode code = ErrorCode.VALIDATION_ERROR;
        return write(exchange, HttpStatus.PAYLOAD_TOO_LARGE, new ErrorBody(code.name(), BODY_TOO_LARGE_MESSAGE, code.retryable()));
    }

    private Mono<Void> write(ServerWebExchange exchange, HttpStatus status, ErrorBody error) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(Mono.fromSupplier(() -> response.bufferFactory().wrap(bytes(error))));
    }

    private byte[] bytes(ErrorBody error) {
        try {
            return json.writeValueAsBytes(new ErrorResponse(error));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot write the error body", e);
        }
    }

    /** The REST error body: {@code { "error": { "code", "message", "retryable" } }} (API contract §1.2, 2.5/2.6 REST errors). */
    private record ErrorResponse(ErrorBody error) {
    }

    private record ErrorBody(String code, String message, boolean retryable) {
    }
}
