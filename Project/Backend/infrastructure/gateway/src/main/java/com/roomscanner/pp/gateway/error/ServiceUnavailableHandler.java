package com.roomscanner.pp.gateway.error;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.gateway.GatewayProperties;
import java.net.ConnectException;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

/**
 * BE-U07: when no instance of a service is registered, or the one chosen refuses the connection, the web app gets
 * {@code 503 TEMPORARILY_UNAVAILABLE} with {@code Retry-After}, not Spring's default error page. Timeouts are left
 * alone: the request may already have reached the service, so telling the caller to resend could repeat it.
 * Every other error, such as the 404 for a path no route matches, goes on to Spring's default handler.
 */
@Component
@Order(-2) // ahead of Spring Boot's default error handler (-1)
class ServiceUnavailableHandler implements WebExceptionHandler {

    private static final String RETRY_LATER_MESSAGE = "The service is busy or starting. Try again in a few seconds.";

    private final ObjectMapper json;
    private final GatewayProperties properties;

    ServiceUnavailableHandler(ObjectMapper json, GatewayProperties properties) {
        this.json = json;
        this.properties = properties;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        var response = exchange.getResponse();
        if (response.isCommitted() || !isUnreachable(error)) {
            return Mono.error(error);
        }
        response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
        response.getHeaders().set(HttpHeaders.RETRY_AFTER, String.valueOf(properties.retryAfterSeconds()));
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return response.writeWith(Mono.fromSupplier(() -> response.bufferFactory().wrap(body())));
    }

    /** True when a service instance was not found (Spring answers that with 503) or refused the connection. */
    static boolean isUnreachable(Throwable error) {
        for (Throwable cause = error; cause != null; cause = nextCause(cause)) {
            if (isConnectionRefused(cause) || isNoInstanceFound(cause)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isConnectionRefused(Throwable error) {
        return error instanceof ConnectException;
    }

    private static boolean isNoInstanceFound(Throwable error) {
        return error instanceof NotFoundException notFound
                && notFound.getStatusCode().isSameCodeAs(HttpStatus.SERVICE_UNAVAILABLE);
    }

    /** The next cause in the chain, or null at its end (a throwable may name itself as its own cause). */
    private static Throwable nextCause(Throwable error) {
        Throwable cause = error.getCause();
        return cause == error ? null : cause;
    }

    private byte[] body() {
        ErrorCode code = ErrorCode.TEMPORARILY_UNAVAILABLE;
        try {
            return json.writeValueAsBytes(new ErrorResponse(new ErrorBody(code.name(), RETRY_LATER_MESSAGE, code.retryable())));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot write the 503 body", e);
        }
    }

    /** The REST error body: {@code { "error": { "code", "message", "retryable" } }} (API contract §1.2, 2.5/2.6 REST errors). */
    private record ErrorResponse(ErrorBody error) {
    }

    private record ErrorBody(String code, String message, boolean retryable) {
    }
}
