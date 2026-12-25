package com.roomscanner.pp.account;

import java.util.List;

import com.roomscanner.pp.account.RegistrationController.ApiError;
import com.roomscanner.pp.account.RegistrationController.ErrorEnvelope;
import com.roomscanner.pp.account.RegistrationFailure.FieldError;

import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Error responses shared by password and Google sign-in. */
@RestControllerAdvice(assignableTypes = {SessionController.class, GoogleSignInController.class})
final class AuthErrors {

    @ExceptionHandler(RegistrationFailure.class)
    ResponseEntity<ErrorEnvelope> failure(RegistrationFailure failure) {
        return ResponseEntity.status(failure.status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorEnvelope(new ApiError(failure.code, failure.getMessage(),
                        failure.status == HttpStatus.SERVICE_UNAVAILABLE, failure.fieldErrors)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorEnvelope> invalidBody() {
        return failure(RegistrationFailure.validation(List.of(new FieldError("body", "Send a valid JSON request."))));
    }

    // Redis failures reach this handler as DataAccessException too.
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorEnvelope> storeUnavailable() {
        return failure(SessionFailures.unavailable());
    }
}
