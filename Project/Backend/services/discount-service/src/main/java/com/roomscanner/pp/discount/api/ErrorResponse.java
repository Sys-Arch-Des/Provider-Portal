package com.roomscanner.pp.discount.api;

/** REST error body, same shape as the contract's {@code Error}: {@code { "error": { code, message, retryable } }}. */
public record ErrorResponse(ErrorBody error) {

    public record ErrorBody(String code, String message, boolean retryable) {
    }

    static ErrorResponse of(String code, String message) {
        return of(code, message, false);
    }

    static ErrorResponse of(String code, String message, boolean retryable) {
        return new ErrorResponse(new ErrorBody(code, message, retryable));
    }
}
