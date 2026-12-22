package com.roomscanner.pp.rating.api;

import com.roomscanner.pp.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Turns every error into {@code { "error": { code, message, retryable } }} (PP contract §1), as discount-service does. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /** No provider identity: the request did not come through the Gateway. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ErrorResponse> missingIdentity(MissingRequestHeaderException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ErrorResponse.of("UNAUTHORIZED", "Missing header " + e.getHeaderName(), false));
    }

    /** A review-list query with a limit outside 1 to 50 or a cursor that cannot be CP's. */
    @ExceptionHandler(RatingController.InvalidQuery.class)
    ResponseEntity<ErrorResponse> invalidQuery(RatingController.InvalidQuery e) {
        return ResponseEntity.badRequest().body(ErrorResponse.of("VALIDATION_ERROR", e.getMessage(), false));
    }

    /** A provider header or limit that is not of the right type. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> badValue(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest()
                .body(ErrorResponse.of("VALIDATION_ERROR", e.getName() + " is not valid", false));
    }

    /** The CP client is closed (the service is shutting down): asking again later may work. */
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ErrorResponse> cannotAsk(IllegalStateException e, HttpServletRequest request) {
        log.warn("Could not ask CP: {}", e.getMessage());
        return unavailable(request);
    }

    /** The request outlived {@code spring.mvc.async.request-timeout}; D1's four attempts normally end well before. */
    @ExceptionHandler(AsyncRequestTimeoutException.class)
    ResponseEntity<ErrorResponse> timedOut(AsyncRequestTimeoutException e, HttpServletRequest request) {
        log.warn("Request to {} timed out waiting for CP", request.getRequestURI());
        return unavailable(request);
    }

    /** The same words as the endpoint's own 503: the review list says "Reviews", the summary "Ratings". */
    private static ResponseEntity<ErrorResponse> unavailable(HttpServletRequest request) {
        String message = request.getRequestURI().endsWith("/reviews")
                ? RatingController.REVIEWS_UNAVAILABLE
                : RatingController.RATINGS_UNAVAILABLE;
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ErrorResponse.of(ErrorCode.TEMPORARILY_UNAVAILABLE.name(), message, true));
    }

    /** Spring's own errors (404 unknown path, 405 wrong method, ...) and anything unexpected (500). */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> fallback(Exception e) {
        if (e instanceof org.springframework.web.ErrorResponse spring) {
            HttpStatusCode status = spring.getStatusCode();
            HttpStatus known = HttpStatus.resolve(status.value());
            return ResponseEntity.status(status)
                    .body(ErrorResponse.of(known != null ? known.name() : "ERROR", e.getMessage(), false));
        }
        log.error("Unexpected error", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of("INTERNAL_ERROR", "Unexpected error", true));
    }
}
