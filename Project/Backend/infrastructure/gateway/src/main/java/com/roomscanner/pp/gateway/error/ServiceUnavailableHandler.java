package com.roomscanner.pp.gateway.error;

import java.net.ConnectException;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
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

    private final ErrorResponses errors;

    ServiceUnavailableHandler(ErrorResponses errors) {
        this.errors = errors;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted() || !isUnreachable(error)) {
            return Mono.error(error);
        }
        return errors.unavailable(exchange);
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
}
