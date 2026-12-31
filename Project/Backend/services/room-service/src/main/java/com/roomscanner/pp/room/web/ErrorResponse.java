package com.roomscanner.pp.room.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * REST error body, same shape as the contract's {@code Error}: {@code { "error": { code, message, retryable } }}.
 * A validation error also has {@code fieldErrors}, as in Account Service, so a form can show each one at its field.
 */
public record ErrorResponse(ErrorBody error) {

    public record ErrorBody(String code, String message, boolean retryable,
                            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<FieldError> fieldErrors) {
    }

    /** {@code message} reads after the field's name, for example "must be greater than 0". */
    public record FieldError(String field, String message) {
    }

    static ErrorResponse of(String code, String message, boolean retryable) {
        return of(code, message, retryable, List.of());
    }

    static ErrorResponse of(String code, String message, boolean retryable, List<FieldError> fieldErrors) {
        return new ErrorResponse(new ErrorBody(code, message, retryable, fieldErrors));
    }
}
