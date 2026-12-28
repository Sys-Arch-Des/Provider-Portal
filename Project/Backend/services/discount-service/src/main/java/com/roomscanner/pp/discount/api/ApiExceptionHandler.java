package com.roomscanner.pp.discount.api;

import com.roomscanner.pp.discount.domain.PackageStateException;
import com.roomscanner.pp.discount.room.DatabaseOutage;
import com.roomscanner.pp.discount.service.DiscountException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Turns every error into {@code { "error": { code, message, retryable } }} (PP contract v0.6 §1), including
 * Spring's own errors (unknown path, wrong method) and unexpected ones, which would otherwise use Spring's default body.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    /** Seconds the caller should wait before trying again when the database does not answer, as in Booking. */
    static final String RETRY_AFTER_SECONDS = "5";

    @ExceptionHandler(DiscountException.class)
    ResponseEntity<ErrorResponse> business(DiscountException e) {
        return ResponseEntity.status(e.getStatus()).body(ErrorResponse.of(e.getCode(), e.getMessage()));
    }

    /** The package's status does not allow the action (edit or start a non-draft, end a non-active package). */
    @ExceptionHandler(PackageStateException.class)
    ResponseEntity<ErrorResponse> packageState(PackageStateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse.of(e.getCode(), e.getMessage()));
    }

    /** No provider identity: the request did not come through the Gateway. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ErrorResponse> missingIdentity(MissingRequestHeaderException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ErrorResponse.of("UNAUTHORIZED", "Missing header " + e.getHeaderName()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> invalidBody(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return badRequest(message);
    }

    /** A path or header value that is not a UUID. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> badValue(MethodArgumentTypeMismatchException e) {
        return badRequest(e.getName() + " is not valid");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> unreadable(HttpMessageNotReadableException e) {
        return badRequest("Request body is not valid JSON");
    }

    /**
     * PostgreSQL refused a row lock (for example it broke a deadlock). The caller can try again. A request waiting for
     * a lock held by another one stops after the 2 s socketTimeout and gets the 503 of a database outage instead (#313).
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    ResponseEntity<ErrorResponse> busy(PessimisticLockingFailureException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ErrorResponse.of("CONCURRENT_UPDATE", "Another request changed this at the same time; try again", true));
    }

    /** A database constraint the service checks did not catch first. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ErrorResponse> constraint(DataIntegrityViolationException e) {
        log.warn("Constraint violation", e);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorResponse.of("CONFLICT", "The change conflicts with existing data"));
    }

    /**
     * Spring's own errors (404 unknown path, 405 wrong method, ...), a database that does not answer (503, #313) and
     * anything unexpected (500). The outage is checked here because Spring wraps it in many types
     * ({@code CannotCreateTransactionException}, {@code JpaSystemException}, ...); {@link DatabaseOutage} reads the whole
     * cause chain.
     */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> fallback(Exception e) {
        if (DatabaseOutage.isOutage(e)) {
            // The class only: the message can hold the database's address.
            log.warn("The database did not answer: {}", e.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                    .body(ErrorResponse.of("TEMPORARILY_UNAVAILABLE", "The discounts are not available right now; try again", true));
        }
        if (e instanceof org.springframework.web.ErrorResponse spring) {
            HttpStatusCode status = spring.getStatusCode();
            HttpStatus known = HttpStatus.resolve(status.value());
            String code = known != null ? known.name() : "ERROR";
            return ResponseEntity.status(status).body(ErrorResponse.of(code, e.getMessage()));
        }
        log.error("Unexpected error", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of("INTERNAL_ERROR", "Unexpected error", true));
    }

    private ResponseEntity<ErrorResponse> badRequest(String message) {
        return ResponseEntity.badRequest().body(ErrorResponse.of("VALIDATION_ERROR", message));
    }
}
