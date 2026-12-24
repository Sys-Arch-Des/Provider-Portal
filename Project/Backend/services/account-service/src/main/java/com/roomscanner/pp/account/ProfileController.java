package com.roomscanner.pp.account;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;

import com.roomscanner.pp.account.ProfileService.CountryView;
import com.roomscanner.pp.account.ProfileService.LogoView;
import com.roomscanner.pp.account.ProfileService.ProfileFailure;
import com.roomscanner.pp.account.ProfileService.ProfileView;
import com.roomscanner.pp.account.RegistrationFailure.FieldError;

/**
 * Profile reads through the Gateway (M2-28a). The account comes from the {@value #PROVIDER_HEADER} header, which the
 * Gateway sets (from the dev account now, from the JWE later) and strips from client requests. It is never read from
 * the path or the body, so a caller can only see their own profile. The one exception is the logo image (M2-28d),
 * which is public like the listings that show it.
 */
@RestController
final class ProfileController {
    static final String PROVIDER_HEADER = "X-Provider-Id";
    private static final String PROFILE = "/api/v1/providers/me/profile";
    /** The version from GET, as the frontend sends it ("3"); an ETag-style quoted value is accepted too. */
    private static final Pattern VERSION = Pattern.compile("(?:W/)?\"?([1-9][0-9]{0,17})\"?");
    private static final CacheControl LOGO_CACHE = CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();
    private final ProfileService service;
    private final ProfileLogos logos;

    ProfileController(ProfileService service, ProfileLogos logos) {
        this.service = service;
        this.logos = logos;
    }

    @GetMapping(value = PROFILE, produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ProfileView> profile(@RequestHeader(value = PROVIDER_HEADER, required = false) String providerId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.profile(accountId(providerId)));
    }

    /**
     * Edits permitted fields (M2-28b). Needs If-Match with the version from GET and an Idempotency-Key (UUID) that
     * stays the same on retries of the same edit.
     */
    @PatchMapping(value = PROFILE, consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ProfileView> update(@RequestHeader(value = PROVIDER_HEADER, required = false) String providerId,
                                       @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                       @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                       @RequestBody JsonNode body) {
        UUID accountId = accountId(providerId);
        long version = version(ifMatch);
        UUID idempotencyKey = idempotencyKey(key);
        ProfileView saved = service.update(accountId, version, idempotencyKey, ProfileEdit.parse(body));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(saved);
    }

    /**
     * Uploads the logo (M2-28d): multipart, field {@code file}, a JPEG, PNG or WebP up to 5 MB. Answers the stored
     * logo. Any refusal or failure keeps the current one.
     */
    @PutMapping(value = "/api/v1/providers/me/logo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<LogoView> uploadLogo(@RequestHeader(value = PROVIDER_HEADER, required = false) String providerId,
                                        @RequestParam(value = "file", required = false) MultipartFile file)
            throws IOException {
        UUID accountId = accountId(providerId);
        if (file == null || file.isEmpty()) throw ProfileFailure.logoMissing();
        if (file.getSize() > LogoImages.MAX_UPLOAD_BYTES) throw ProfileFailure.imageTooLarge();
        LogoView logo = logos.upload(accountId, file.getBytes());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(logo);
    }

    /** Public: search results and the profile page load it with a plain {@code <img>}. Each upload has a new ID. */
    @GetMapping("/api/v1/providers/{accountId}/logo/{logoId}.webp")
    ResponseEntity<byte[]> logo(@PathVariable String accountId, @PathVariable String logoId) {
        UUID account = uuidOrNull(accountId);
        UUID logo = uuidOrNull(logoId);
        if (account == null || logo == null) return ResponseEntity.notFound().build();
        return logos.content(account, logo)
                .map(bytes -> ResponseEntity.ok().cacheControl(LOGO_CACHE).contentType(MediaType.parseMediaType("image/webp"))
                        .header("X-Content-Type-Options", "nosniff").body(bytes))
                .orElseGet(() -> ResponseEntity.notFound().build());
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
                .body(new ErrorEnvelope(new ApiError(failure.code, failure.getMessage(), failure.retryable,
                        failure.fieldErrors)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorEnvelope> invalidBody() {
        return failure(ProfileFailure.validation(List.of(new FieldError("body", "Send a valid JSON object."))));
    }

    /** The servlet refuses a body over {@code spring.servlet.multipart.max-file-size} before the controller runs. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorEnvelope> uploadTooLarge() {
        return failure(ProfileFailure.imageTooLarge());
    }

    @ExceptionHandler(MultipartException.class)
    ResponseEntity<ErrorEnvelope> unreadableUpload() {
        return failure(ProfileFailure.logoMissing());
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorEnvelope> databaseUnavailable() {
        return failure(ProfileFailure.unavailable());
    }

    private static UUID uuidOrNull(String value) {
        if (value == null || value.length() != 36) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static UUID accountId(String value) {
        if (value == null || value.length() != 36) throw ProfileFailure.unauthenticated();
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw ProfileFailure.unauthenticated();
        }
    }

    private static long version(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) throw ProfileFailure.versionRequired();
        var match = VERSION.matcher(ifMatch.strip());
        if (!match.matches()) {
            throw ProfileFailure.validation(List.of(new FieldError("If-Match", "Send the profile version number.")));
        }
        return Long.parseLong(match.group(1));
    }

    private static UUID idempotencyKey(String value) {
        if (value != null && value.length() == 36) {
            try {
                return UUID.fromString(value);
            } catch (IllegalArgumentException e) {
                // falls through to the validation error
            }
        }
        throw ProfileFailure.validation(List.of(new FieldError("Idempotency-Key", "Send a UUID and reuse it on retries.")));
    }

    record ErrorEnvelope(ApiError error) {}
    record ApiError(String code, String message, boolean retryable, List<RegistrationFailure.FieldError> fieldErrors) {}
}
