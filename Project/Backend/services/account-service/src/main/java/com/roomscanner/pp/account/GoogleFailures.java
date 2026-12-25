package com.roomscanner.pp.account;

import org.springframework.http.HttpStatus;

/** The callback sends only the code of these failures to the web app. The other requests answer with the usual body. */
final class GoogleFailures {
    private GoogleFailures() {}

    static RegistrationFailure unavailable() {
        return new RegistrationFailure(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_SIGN_IN_UNAVAILABLE",
                "Google sign-in is unavailable right now. Try again later.");
    }

    static RegistrationFailure expired() {
        return new RegistrationFailure(HttpStatus.UNAUTHORIZED, "GOOGLE_SIGN_IN_EXPIRED",
                "This Google sign-in has expired. Start again.");
    }

    static RegistrationFailure cancelled() {
        return new RegistrationFailure(HttpStatus.UNAUTHORIZED, "GOOGLE_SIGN_IN_CANCELLED",
                "Google sign-in was cancelled.");
    }

    static RegistrationFailure failed() {
        return new RegistrationFailure(HttpStatus.UNAUTHORIZED, "GOOGLE_SIGN_IN_FAILED",
                "We couldn't confirm your Google account. Start again.");
    }

    static RegistrationFailure accountNotFound() {
        return new RegistrationFailure(HttpStatus.NOT_FOUND, "GOOGLE_ACCOUNT_NOT_FOUND",
                "No provider account uses this Google account.");
    }
}
