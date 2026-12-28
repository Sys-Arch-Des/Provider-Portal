package com.roomscanner.pp.account;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

import com.roomscanner.pp.account.GoogleRegistration.Finished;
import com.roomscanner.pp.account.GoogleRegistration.FormRequired;
import com.roomscanner.pp.account.RegistrationFailure.FieldError;
import com.roomscanner.pp.account.SessionController.TokenResponse;

import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(GoogleSignInController.PATH)
final class GoogleSignInController {
    static final String PATH = "/api/v1/auth/google";
    /** The web app's page that finishes the sign-in. It is on the same origin as the callback. */
    static final String RESULT_PAGE = "/sign-in/google";
    private static final String BROWSER = "pp_google_sign_in";

    private final GoogleSignInService google;
    private final GoogleRegistration registrations;
    private final GoogleProperties settings;

    GoogleSignInController(GoogleSignInService google, GoogleRegistration registrations, GoogleProperties settings) {
        this.google = google;
        this.registrations = registrations;
        this.settings = settings;
    }

    /** The web app sends the browser to the returned address. A failure still reaches the page as a normal error. */
    @PostMapping(value = "/start", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<StartResponse> start() {
        var start = google.start();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie(start.browser(), GoogleSignInService.ATTEMPT_LIFETIME))
                .body(new StartResponse(start.authorizationUrl()));
    }

    /** Google sends the browser here, so every outcome is a redirect back to the web app. */
    @GetMapping("/callback")
    ResponseEntity<Void> callback(@CookieValue(value = BROWSER, required = false) String browser,
                                  @RequestParam(required = false) String state,
                                  @RequestParam(required = false) String code,
                                  @RequestParam(required = false) String error) {
        if (!settings.configured()) throw GoogleFailures.unavailable();
        // Anyone can link to this address. Leave the cookie alone, so a foreign callback cannot end a real attempt.
        if (!google.startedBy(browser, state)) return toWebApp("error", GoogleFailures.expired().code).build();
        try {
            if (error != null || code == null) {
                throw "access_denied".equals(error) ? GoogleFailures.cancelled() : GoogleFailures.failed();
            }
            return toWebApp("code", google.confirm(browser, code)).build();
        } catch (RegistrationFailure failure) {
            return ended(failure);
        } catch (DataAccessException e) {
            return ended(GoogleFailures.unavailable());
        }
    }

    @PostMapping(value = "/session", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> session(@CookieValue(value = BROWSER, required = false) String browser,
                                          @RequestBody SessionRequest body) {
        if (body.code() == null || body.code().isBlank()) {
            throw RegistrationFailure.validation(List.of(new FieldError("code", "Send the sign-in code.")));
        }
        var next = google.exchange(browser, body.code());
        // 202: Google confirmed the user, but there is no account until the form is sent.
        var response = ResponseEntity.status(next instanceof FormRequired ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO));
        return switch (next) {
            case Finished finished -> response.body(TokenResponse.of(finished.tokens()));
            case FormRequired form -> response.body(form);
        };
    }

    @PostMapping(value = "/registration", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TokenResponse> register(@RequestBody JsonNode body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(TokenResponse.of(registrations.submit(GoogleRegistrationForm.parse(body))));
    }

    private ResponseEntity<Void> ended(RegistrationFailure failure) {
        return toWebApp("error", failure.code).header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO)).build();
    }

    // Browsers keep the part after # to themselves, so the code reaches no server log and no Referer header.
    private ResponseEntity.BodyBuilder toWebApp(String name, String value) {
        return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .location(URI.create(settings.callbackUrl()).resolve(RESULT_PAGE + "#" + name + "=" + value));
    }

    // Lax lets the browser send the cookie when Google returns it here, but not with another site's requests.
    private String cookie(String value, Duration lifetime) {
        return ResponseCookie.from(BROWSER, value).httpOnly(true).secure(settings.callbackUrl().startsWith("https:"))
                .sameSite("Lax").path(PATH).maxAge(lifetime).build().toString();
    }

    record StartResponse(String authorizationUrl) {}
    record SessionRequest(String code) {}
}
