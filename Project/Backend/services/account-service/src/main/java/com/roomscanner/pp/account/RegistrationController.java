package com.roomscanner.pp.account;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.roomscanner.pp.account.RegistrationFailure.FieldError;
import com.roomscanner.pp.account.RegistrationService.ActivationLink;
import com.roomscanner.pp.account.RegistrationService.ActivationResult;
import com.roomscanner.pp.account.RegistrationService.RegistrationResult;
import com.roomscanner.pp.account.RegistrationService.ResendResult;

@RestController
@RequestMapping("/api/account")
final class RegistrationController {
    private static final String KEY = "Idempotency-Key";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private final RegistrationService service;

    RegistrationController(RegistrationService service) {
        this.service = service;
    }

    @PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RegistrationResult> register(@RequestHeader(value = KEY, required = false) String key,
                                                @RequestBody JsonNode body) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(service.register(requestKey(key), RegistrationForm.parse(body)));
    }

    @PostMapping(value = "/activate", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ActivationResponse> activate(@RequestBody LinkRequest body) {
        ActivationResult result = service.activate(link(body.accountId(), body.version(), body.token()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ActivationResponse(result));
    }

    @PostMapping(value = "/resend-activation", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ResendResult> resend(@RequestHeader(value = KEY, required = false) String key,
                                        @RequestBody ResendRequest body) {
        UUID accountId = accountId(body.accountId());
        if (body.registrationKey() != null && (body.version() != null || body.token() != null)) {
            throw RegistrationFailure.validation(List.of(new FieldError("body", "Provide one resend credential.")));
        }
        UUID registrationKey = body.registrationKey() == null ? null : requestKey(body.registrationKey());
        ActivationLink link = registrationKey == null ? link(body.accountId(), body.version(), body.token()) : null;
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(service.resend(accountId, requestKey(key), registrationKey, link));
    }

    @GetMapping(value = "/activate", produces = MediaType.TEXT_HTML_VALUE)
    ResponseEntity<String> confirm(@RequestParam String accountId, @RequestParam Integer version, @RequestParam String token) {
        ActivationLink link = link(accountId, version, token);
        return page(HttpStatus.OK, "Activate your account", form(link, "activate", "Activate account", ""));
    }

    @PostMapping(value = "/activate", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.TEXT_HTML_VALUE)
    ResponseEntity<String> activateFromEmail(@RequestParam String accountId, @RequestParam Integer version,
                                              @RequestParam String token) {
        ActivationLink link = link(accountId, version, token);
        try {
            service.activate(link);
            return page(HttpStatus.OK, "Your account is active", "<p>You can return to the Provider Portal.</p>");
        } catch (RegistrationFailure e) {
            if (e.status != HttpStatus.GONE) throw e;
            String requestId = hidden("requestId", UUID.randomUUID().toString());
            return page(HttpStatus.GONE, "This activation link expired",
                    form(link, "resend-activation", "Send another email", requestId));
        }
    }

    @PostMapping(value = "/resend-activation", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.TEXT_HTML_VALUE)
    ResponseEntity<String> resendFromEmail(@RequestParam String accountId, @RequestParam Integer version,
                                          @RequestParam String token, @RequestParam String requestId) {
        ActivationLink link = link(accountId, version, token);
        ResendResult result = service.resend(link.accountId(), requestKey(requestId), null, link);
        String title = "ACTIVE".equals(result.status()) ? "Your account is active" : "Check your email";
        return page(HttpStatus.OK, title, "<p>You can return to the Provider Portal.</p>");
    }

    @ExceptionHandler(RegistrationFailure.class)
    ResponseEntity<ErrorEnvelope> failure(RegistrationFailure failure) {
        boolean retryable = failure.status == HttpStatus.SERVICE_UNAVAILABLE
                || failure.status == HttpStatus.TOO_MANY_REQUESTS;
        var response = ResponseEntity.status(failure.status).contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer");
        if (failure.status == HttpStatus.TOO_MANY_REQUESTS) response.header("Retry-After", "60");
        return response.body(new ErrorEnvelope(new ApiError(
                failure.code, failure.getMessage(), retryable, failure.fieldErrors)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorEnvelope> invalidBody() {
        return failure(RegistrationFailure.validation(List.of(new FieldError("body", "Send a valid JSON request."))));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorEnvelope> databaseUnavailable() {
        return failure(RegistrationFailure.unavailable());
    }

    private static UUID requestKey(String text) {
        UUID key = uuid(text);
        if (key == null || key.version() != 4 || key.variant() != 2) {
            throw RegistrationFailure.validation(List.of(new FieldError("idempotencyKey", "Use a random UUID v4.")));
        }
        return key;
    }

    private static UUID accountId(String value) {
        UUID id = uuid(value);
        if (id == null) throw RegistrationFailure.invalidLink();
        return id;
    }

    private static UUID uuid(String value) {
        if (value == null || value.length() != 36) return null;
        try {
            UUID id = UUID.fromString(value);
            return id.toString().equalsIgnoreCase(value) ? id : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static ActivationLink link(String accountId, Integer version, String token) {
        if (version == null || version < 1 || token == null || !TOKEN.matcher(token).matches()) {
            throw RegistrationFailure.invalidLink();
        }
        return new ActivationLink(accountId(accountId), version, token);
    }

    private static String form(ActivationLink link, String action, String button, String extra) {
        // Link fields are already restricted to UUID, integer and base64url characters.
        return "<form method=\"post\" action=\"" + action + "\">"
                + hidden("accountId", link.accountId().toString()) + hidden("version", Integer.toString(link.version()))
                + hidden("token", link.token()) + extra + "<button>" + button + "</button></form>";
    }

    private static String hidden(String name, String value) {
        return "<input type=\"hidden\" name=\"" + name + "\" value=\"" + value + "\">";
    }

    private static ResponseEntity<String> page(HttpStatus status, String title, String content) {
        return ResponseEntity.status(status).contentType(MediaType.TEXT_HTML).cacheControl(CacheControl.noStore())
                .header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy", "default-src 'none'; form-action 'self'; frame-ancestors 'none'")
                .body("""
                        <!doctype html><html lang="en"><head><meta charset="utf-8">
                        <meta name="viewport" content="width=device-width, initial-scale=1"><title>%s</title></head>
                        <body><main><h1>%s</h1>%s</main></body></html>
                        """.formatted(title, title, content));
    }

    record LinkRequest(String accountId, Integer version, String token) {}
    record ResendRequest(String accountId, Integer version, String token, String registrationKey) {}
    record ActivationResponse(ActivationResult status) {}
    record ErrorEnvelope(ApiError error) {}
    record ApiError(String code, String message, boolean retryable, List<FieldError> fieldErrors) {}
}
