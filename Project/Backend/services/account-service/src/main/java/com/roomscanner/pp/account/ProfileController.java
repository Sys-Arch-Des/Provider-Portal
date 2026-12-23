package com.roomscanner.pp.account;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.roomscanner.pp.account.ProfileService.CountryView;
import com.roomscanner.pp.account.ProfileService.ProfileFailure;
import com.roomscanner.pp.account.ProfileService.ProfileView;

/**
 * Profile reads through the Gateway (M2-28a). The account comes from the {@value #PROVIDER_HEADER} header, which the
 * Gateway sets (from the dev account now, from the JWE later) and strips from client requests. It is never read from
 * the path or the body, so a caller can only see their own profile.
 */
@RestController
final class ProfileController {
    static final String PROVIDER_HEADER = "X-Provider-Id";
    private final ProfileService service;

    ProfileController(ProfileService service) {
        this.service = service;
    }

    @GetMapping(value = "/api/v1/providers/me/profile", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ProfileView> profile(@RequestHeader(value = PROVIDER_HEADER, required = false) String providerId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.profile(accountId(providerId)));
    }

    /** Public: registration (PP-REG-S04) needs the list before anyone has signed in. */
    @GetMapping(value = "/api/v1/reference/countries", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<List<CountryView>> countries() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofHours(1))).body(service.countries());
    }

    @ExceptionHandler(ProfileFailure.class)
    ResponseEntity<ErrorEnvelope> failure(ProfileFailure failure) {
        return ResponseEntity.status(failure.status).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(new ErrorEnvelope(new ApiError(failure.code, failure.getMessage(),
                        failure.status == HttpStatus.SERVICE_UNAVAILABLE, List.of())));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ErrorEnvelope> databaseUnavailable() {
        return failure(ProfileFailure.unavailable());
    }

    private static UUID accountId(String value) {
        if (value == null || value.length() != 36) throw ProfileFailure.unauthenticated();
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw ProfileFailure.unauthenticated();
        }
    }

    record ErrorEnvelope(ApiError error) {}
    record ApiError(String code, String message, boolean retryable, List<RegistrationFailure.FieldError> fieldErrors) {}
}
