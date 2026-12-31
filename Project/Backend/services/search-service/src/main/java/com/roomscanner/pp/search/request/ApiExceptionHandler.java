package com.roomscanner.pp.search.request;

import com.roomscanner.pp.search.query.UnknownProviderException;
import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.UnknownCountryException;
import com.roomscanner.pp.search.shard.UnknownRoomException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Every REST error as {@code { "error": { code, message, retryable } }}, with the codes of the Kafka replies. */
@RestControllerAdvice
class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    record ErrorResponse(ErrorBody error) {}

    record ErrorBody(String code, String message, boolean retryable) {}

    @ExceptionHandler(UnknownProviderException.class)
    ResponseEntity<ErrorResponse> unknownProvider() {
        return answer(HttpStatus.NOT_FOUND, "PROVIDER_NOT_FOUND", "Provider not found", false);
    }

    @ExceptionHandler(UnknownRoomException.class)
    ResponseEntity<ErrorResponse> unknownRoom() {
        return answer(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "Room not found", false);
    }

    /** A rule of the search is broken. The message is ours. */
    @ExceptionHandler({IllegalArgumentException.class, UnknownCountryException.class})
    ResponseEntity<ErrorResponse> wrongCriteria(RuntimeException wrong) {
        return answer(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", wrong.getMessage(), false);
    }

    /** A date, number or filter value that cannot be read, or no date at all. */
    @ExceptionHandler({BindException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<ErrorResponse> unreadableValue() {
        return answer(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "The search has a value that is missing or cannot be read", false);
    }

    @ExceptionHandler({SearchDatabaseUnavailableException.class, DataAccessException.class})
    ResponseEntity<ErrorResponse> databaseFailure(RuntimeException failure) {
        log.warn("A search was not answered: {}", failure.toString());
        var error = new ErrorBody("TEMPORARILY_UNAVAILABLE", "Search is temporarily unavailable", true);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "5")
                .body(new ErrorResponse(error));
    }

    /** Spring's own errors (unknown path, wrong method) and anything unexpected. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> fallback(Exception failure) {
        if (failure instanceof org.springframework.web.ErrorResponse spring) {
            HttpStatus known = HttpStatus.resolve(spring.getStatusCode().value());
            return answer(spring.getStatusCode(), known == null ? "ERROR" : known.name(), failure.getMessage(), false);
        }
        log.error("Unexpected error", failure);
        return answer(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Unexpected error", true);
    }

    private static ResponseEntity<ErrorResponse> answer(HttpStatusCode status, String code, String message,
            boolean retryable) {
        return ResponseEntity.status(status).body(new ErrorResponse(new ErrorBody(code, message, retryable)));
    }
}
