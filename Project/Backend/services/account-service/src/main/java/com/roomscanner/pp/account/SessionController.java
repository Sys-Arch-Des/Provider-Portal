package com.roomscanner.pp.account;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.roomscanner.pp.account.RegistrationController.ApiError;
import com.roomscanner.pp.account.RegistrationController.ErrorEnvelope;
import com.roomscanner.pp.account.RegistrationFailure.FieldError;
import com.roomscanner.pp.account.SessionService.IssuedTokens;

import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/auth", produces = MediaType.APPLICATION_JSON_VALUE)
final class SessionController {
    private static final String BEARER = "Bearer ";
    private final SessionService sessions;

    SessionController(SessionService sessions) {
        this.sessions = sessions;
    }

    @PostMapping("/login")
    ResponseEntity<TokenResponse> login(@RequestBody LoginRequest body) {
        var errors = new ArrayList<FieldError>();
        if (blank(body.identifier())) errors.add(new FieldError("identifier", "Enter your email or phone number."));
        if (blank(body.password())) errors.add(new FieldError("password", "Enter your password."));
        if (!errors.isEmpty()) throw RegistrationFailure.validation(errors);
        return noStore(HttpStatus.OK).body(TokenResponse.of(sessions.signIn(body.identifier(), body.password())));
    }

    @PostMapping("/refresh")
    ResponseEntity<TokenResponse> refresh(@RequestBody RefreshRequest body) {
        return noStore(HttpStatus.OK).body(TokenResponse.of(sessions.refresh(required(body))));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@RequestBody RefreshRequest body) {
        sessions.logout(required(body));
        return noStore(HttpStatus.NO_CONTENT).build();
    }

    @GetMapping("/session")
    ResponseEntity<SessionResponse> session(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (authorization == null || !authorization.startsWith(BEARER)) throw SessionFailures.invalidSession();
        var access = sessions.authenticate(authorization.substring(BEARER.length()));
        return noStore(HttpStatus.OK).body(new SessionResponse(access.accountId(), access.role(), access.sessionId(),
                access.expiresAt()));
    }

    @ExceptionHandler(RegistrationFailure.class)
    ResponseEntity<ErrorEnvelope> failure(RegistrationFailure failure) {
        return noStore(failure.status).contentType(MediaType.APPLICATION_JSON).body(new ErrorEnvelope(new ApiError(failure.code, failure.getMessage(),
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

    private static String required(RefreshRequest body) {
        if (blank(body.refreshToken())) {
            throw RegistrationFailure.validation(List.of(new FieldError("refreshToken", "Send the refresh token.")));
        }
        return body.refreshToken();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static ResponseEntity.BodyBuilder noStore(HttpStatus status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore());
    }

    record LoginRequest(String identifier, String password) {}
    record RefreshRequest(String refreshToken) {}
    record SessionResponse(UUID accountId, String role, UUID sessionId, Instant expiresAt) {}

    record TokenResponse(String tokenType, String accessToken, Instant accessExpiresAt,
                         String refreshToken, Instant refreshExpiresAt) {
        static TokenResponse of(IssuedTokens issued) {
            return new TokenResponse("Bearer", issued.accessToken(), issued.access().expiresAt(),
                    issued.refreshToken(), issued.refresh().expiresAt());
        }
    }
}
