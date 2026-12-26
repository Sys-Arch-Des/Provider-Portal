package com.roomscanner.pp.account;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;

import com.roomscanner.pp.account.GoogleClient.GoogleUser;
import com.roomscanner.pp.account.GoogleRegistration.Finished;
import com.roomscanner.pp.account.GoogleRegistration.Next;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Turns a Google sign-in into a RoomScanner session. The browser holds one random secret in a cookie. State, nonce and
 * PKCE verifier are derived from it, so nothing is saved before Google confirms the user, and any copy of the service
 * can answer the callback.
 */
@Service
final class GoogleSignInService {
    private static final Logger log = LoggerFactory.getLogger(GoogleSignInService.class);

    static final Duration ATTEMPT_LIFETIME = Duration.ofMinutes(10);
    static final Duration CODE_LIFETIME = Duration.ofMinutes(1);
    private static final Pattern BROWSER_SECRET = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final GoogleClient google;
    private final SessionTokens tokens;
    private final SessionService sessions;
    private final GoogleRegistration registrations;
    private final RegistrationSecrets secrets;
    private final JdbcTemplate directory;
    private final Clock clock;

    GoogleSignInService(GoogleClient google, SessionTokens tokens, SessionService sessions,
                        GoogleRegistration registrations, RegistrationSecrets secrets,
                        @Qualifier("directoryDataSource") DataSource directory, Clock clock) {
        this.google = google;
        this.tokens = tokens;
        this.sessions = sessions;
        this.registrations = registrations;
        this.secrets = secrets;
        this.directory = new JdbcTemplate(directory);
        this.clock = clock;
    }

    Start start() {
        google.requireConfigured();
        tokens.requireConfigured();
        String browser = secrets.newToken();
        return new Start(browser, google.authorizationUrl(derive(browser, "state"), derive(browser, "nonce"),
                base64(sha256(derive(browser, "verifier")))));
    }

    boolean startedBy(String browser, String state) {
        return browser != null && state != null && BROWSER_SECRET.matcher(browser).matches()
                && MessageDigest.isEqual(bytes(derive(browser, "state")), bytes(state));
    }

    /** Checks Google's answer and returns the one-time code for the web app. */
    String confirm(String browser, String googleCode) {
        GoogleUser user = google.identify(googleCode, derive(browser, "verifier"), derive(browser, "nonce"));
        ExternalIdentity identity = user.identity();
        String code = secrets.newToken();
        Instant now = clock.instant();
        registrations.open(identity, user.email());
        directory.update("DELETE FROM sso_sign_in_code WHERE expires_at <= ?", Timestamp.from(now));
        save(new SavedCode(RegistrationSecrets.hash(code), RegistrationSecrets.hash(browser), identity,
                Timestamp.from(now.plus(CODE_LIFETIME))));
        return code;
    }

    /** Signs in a returning user, or says what a new one still has to do. */
    Next exchange(String browser, String code) {
        google.requireConfigured();
        if (browser == null) throw GoogleFailures.expired();
        SavedCode used = directory.query("""
                DELETE FROM sso_sign_in_code WHERE code_hash = ? AND browser_hash = ? AND expires_at > ?
                RETURNING code_hash, browser_hash, issuer, subject, expires_at
                """, (rs, row) -> new SavedCode(rs.getString("code_hash"), rs.getString("browser_hash"),
                        new ExternalIdentity(rs.getString("issuer"), rs.getString("subject")), rs.getTimestamp("expires_at")),
                RegistrationSecrets.hash(code), RegistrationSecrets.hash(browser), Timestamp.from(clock.instant()))
                .stream().findFirst().orElseThrow(GoogleFailures::expired);
        // No directory connection is held from here on. Otherwise a slow shard could stop sign-in on the other one.
        try {
            return sessions.signIn(used.identity()).<Next>map(Finished::new)
                    .orElseGet(() -> registrations.resume(used.identity()));
        } catch (RuntimeException failure) {
            // Nothing was handed out, so the web app can send the same code again until it expires.
            try {
                save(used);
            } catch (DataAccessException e) {
                log.warn("A Google sign-in code could not be saved again after a failure");
            }
            throw failure;
        }
    }

    private void save(SavedCode code) {
        directory.update("""
                INSERT INTO sso_sign_in_code (code_hash, browser_hash, issuer, subject, expires_at) VALUES (?, ?, ?, ?, ?)
                """, code.hash(), code.browserHash(), code.identity().issuer(), code.identity().subject(), code.expiresAt());
    }

    /** A separate value for each purpose. None of them reveals the browser's secret or another value. */
    private static String derive(String browser, String purpose) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(bytes(browser), "HmacSHA256"));
            return base64(mac.doFinal(bytes(purpose)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot derive Google sign-in values", e);
        }
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes(value));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot hash the Google code verifier", e);
        }
    }

    private static String base64(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    record Start(String browser, String authorizationUrl) {}

    private record SavedCode(String hash, String browserHash, ExternalIdentity identity, Timestamp expiresAt) {}
}
