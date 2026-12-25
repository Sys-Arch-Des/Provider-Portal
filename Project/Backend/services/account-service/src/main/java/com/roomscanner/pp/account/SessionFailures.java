package com.roomscanner.pp.account;

import org.springframework.http.HttpStatus;

final class SessionFailures {
    private SessionFailures() {}

    /** One response for every refused sign-in. It must not show whether the account exists or is blocked. */
    static RegistrationFailure signInRejected() {
        return new RegistrationFailure(HttpStatus.UNAUTHORIZED, "SIGN_IN_REJECTED",
                "We couldn't sign you in. Check your details. After several failed attempts, wait five minutes before trying again.");
    }

    static RegistrationFailure invalidSession() {
        return new RegistrationFailure(HttpStatus.UNAUTHORIZED, "INVALID_SESSION", "Your session has ended. Sign in again.");
    }

    static RegistrationFailure unavailable() {
        return new RegistrationFailure(HttpStatus.SERVICE_UNAVAILABLE, "TEMPORARILY_UNAVAILABLE",
                "Sign-in is temporarily unavailable. Try again shortly.");
    }
}
