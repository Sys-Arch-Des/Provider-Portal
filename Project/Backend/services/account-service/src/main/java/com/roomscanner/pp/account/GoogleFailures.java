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

    /** Shown only to someone who proved to Google that the email is theirs. */
    static RegistrationFailure emailInUse() {
        return new RegistrationFailure(HttpStatus.CONFLICT, "GOOGLE_EMAIL_IN_USE",
                "An account already uses this email. Sign in the way you registered.");
    }
}
