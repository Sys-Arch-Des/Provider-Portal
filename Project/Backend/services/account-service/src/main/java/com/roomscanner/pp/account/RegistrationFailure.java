package com.roomscanner.pp.account;

import java.util.List;

import org.springframework.http.HttpStatus;

final class RegistrationFailure extends RuntimeException {
    final HttpStatus status;
    final String code;
    final List<FieldError> fieldErrors;

    RegistrationFailure(HttpStatus status, String code, String message) {
        this(status, code, message, List.of());
    }

    RegistrationFailure(HttpStatus status, String code, String message, List<FieldError> fieldErrors) {
        super(message);
        this.status = status;
        this.code = code;
        this.fieldErrors = List.copyOf(fieldErrors);
    }

    static RegistrationFailure validation(List<FieldError> errors) {
        return new RegistrationFailure(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "Check the highlighted fields.", errors);
    }

    static RegistrationFailure invalidLink() {
        return new RegistrationFailure(HttpStatus.NOT_FOUND, "INVALID_ACTIVATION_LINK", "This activation link is invalid.");
    }

    static RegistrationFailure unavailable() {
        return new RegistrationFailure(HttpStatus.SERVICE_UNAVAILABLE, "TEMPORARILY_UNAVAILABLE",
                "Registration is temporarily unavailable. Retry with the same request.");
    }

    static RegistrationFailure expiredAttempt() {
        return new RegistrationFailure(HttpStatus.CONFLICT, "REGISTRATION_ATTEMPT_EXPIRED",
                "This registration attempt expired. Start a new attempt.");
    }

    record FieldError(String field, String message) {}
}
