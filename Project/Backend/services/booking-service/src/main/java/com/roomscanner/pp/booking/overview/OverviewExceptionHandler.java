package com.roomscanner.pp.booking.overview;

import com.roomscanner.pp.booking.shard.ShardUnavailableException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * The errors of {@link ProviderBookingController}, as {@code { "error": { code, message, retryable } }} like the rest of
 * the service. It comes first for this controller; what it does not handle goes on to the service-wide handler.
 */
@RestControllerAdvice(assignableTypes = ProviderBookingController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class OverviewExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(OverviewExceptionHandler.class);

    record ErrorResponse(ErrorBody error) {}

    record ErrorBody(String code, String message, boolean retryable) {}

    @ExceptionHandler(OverviewRefused.class)
    ResponseEntity<ErrorResponse> refused(OverviewRefused refused) {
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

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ErrorResponse> missingValue(MissingServletRequestParameterException missing) {
        return answer(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", missing.getParameterName() + " is missing", false);
    }

    /** One shard that does not answer is enough: a list without its bookings would look complete. */
    @ExceptionHandler({DataAccessException.class, TransactionException.class, ShardUnavailableException.class})
    ResponseEntity<ErrorResponse> databaseFailure(RuntimeException failure, HttpServletRequest request) {
        // Class name only: a database message can carry a customer's data.
        log.atLevel(failure instanceof NonTransientDataAccessException ? Level.ERROR : Level.WARN)
                .log("{} failed ({})", request.getRequestURI(), failure.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "5")
                .body(new ErrorResponse(new ErrorBody("TEMPORARILY_UNAVAILABLE", "Please try again", true)));
    }

    private static ResponseEntity<ErrorResponse> answer(HttpStatusCode status, String code, String message,
            boolean retryable) {
        return ResponseEntity.status(status).body(new ErrorResponse(new ErrorBody(code, message, retryable)));
    }
}
