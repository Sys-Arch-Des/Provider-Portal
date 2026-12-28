package com.roomscanner.pp.booking.reservation;

import com.roomscanner.pp.booking.shard.ShardUnavailableException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Every REST error as {@code { "error": { code, message, retryable } }}, as in the other PP services. */
@RestControllerAdvice
class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    record ErrorResponse(ErrorBody error) {}

    record ErrorBody(String code, String message, boolean retryable) {}

    @ExceptionHandler(BookingRefused.class)
    ResponseEntity<ErrorResponse> refused(BookingRefused refused) {
        return answer(refused.status(), refused.code(), refused.getMessage(), false);
    }

    /** No provider: the request did not come through the Gateway. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ErrorResponse> missingIdentity(MissingRequestHeaderException missing) {
        return answer(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Missing header " + missing.getHeaderName(), false);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorResponse> badValue(MethodArgumentTypeMismatchException bad) {
        return answer(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", bad.getName() + " is not valid", false);
    }

    /** No body, or not JSON. The message stays out: it can quote what was sent. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> badBody() {
        return answer(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "The request body is not valid", false);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, ShardUnavailableException.class})
    ResponseEntity<ErrorResponse> databaseFailure(RuntimeException failure, HttpServletRequest request) {
        // Class name only: a database message can carry a customer's data.
        log.atLevel(failure instanceof NonTransientDataAccessException ? Level.ERROR : Level.WARN)
                .log("{} failed ({})", request.getRequestURI(), failure.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "5")
                .body(new ErrorResponse(new ErrorBody("TEMPORARILY_UNAVAILABLE", "Please try again", true)));
    }

    /** Spring's own errors (unknown path, wrong method) and anything unexpected. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> fallback(Exception failure) {
        if (failure instanceof org.springframework.web.ErrorResponse spring) {
            HttpStatusCode status = spring.getStatusCode();
            HttpStatus known = HttpStatus.resolve(status.value());
            return answer(status, known == null ? "ERROR" : known.name(), failure.getMessage(), false);
        }
        log.error("Unexpected error", failure);
        return answer(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Unexpected error", true);
    }

    private static ResponseEntity<ErrorResponse> answer(HttpStatusCode status, String code, String message,
            boolean retryable) {
        return ResponseEntity.status(status).body(new ErrorResponse(new ErrorBody(code, message, retryable)));
    }
}
