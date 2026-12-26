package com.roomscanner.pp.account;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import javax.sql.DataSource;

import com.roomscanner.pp.account.GoogleRegistrationForm.Details;
import com.roomscanner.pp.account.RegistrationService.Reservation;
import com.roomscanner.pp.account.SessionService.IssuedTokens;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Registers a verified Google user. The attempt is STARTED while the form is open and PENDING once the details hold a
 * place in the directory. From then on it can only finish with those details or be released by the recovery task.
 */
@Service
final class GoogleRegistration {
    static final Duration FORM_LIFETIME = Duration.ofMinutes(30);
    /** Long enough to repeat a submission whose answer was lost, and no longer, because the token opens a session. */
    static final Duration REPEAT_LIFETIME = Duration.ofMinutes(2);
    private static final Logger log = LoggerFactory.getLogger(GoogleRegistration.class);

    private static final String ATTEMPT = """
            SELECT a.attempt_id, a.attempt_token_hash, a.status, a.started_at, a.completed_at, a.sso_issuer, a.sso_subject,
                   a.accepted_fields->>'email' AS email, a.accepted_fields->>'companyName' AS company_name,
                   a.accepted_fields->>'address' AS address, a.accepted_fields->>'countryOfResidence' AS country,
                   a.accepted_fields->>'phone' AS phone, p.account_id, s.destination_ref
              FROM registration_attempt a
              LEFT JOIN account_placement p ON p.registration_attempt_id = a.attempt_id
              LEFT JOIN shard s ON s.shard_id = p.shard_id
            """;

    private final RegistrationService registrations;
    private final SessionService sessions;
    private final RegistrationSecrets secrets;
    private final JdbcTemplate directory;
    private final TransactionTemplate directoryTx;
    private final Clock clock;

    GoogleRegistration(RegistrationService registrations, SessionService sessions, RegistrationSecrets secrets,
                       @Qualifier("directoryDataSource") DataSource directory, Clock clock) {
        this.registrations = registrations;
        this.sessions = sessions;
        this.secrets = secrets;
        this.directory = new JdbcTemplate(directory);
        directoryTx = new TransactionTemplate(new JdbcTransactionManager(directory));
        this.clock = clock;
    }

    /** Remembers the verified email of a user who has no account yet. An open attempt is kept and resumed. */
    void open(ExternalIdentity identity, String verifiedEmail) {
        if (hasAccount(identity)) return;
        if (verifiedEmail == null) {
            log.warn("Google registration refused: the account has no verified email");
            throw GoogleFailures.failed();
        }
        directory.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status, accepted_fields,
                    sso_issuer, sso_subject, started_at)
                VALUES (?, ?, 'SSO', 'STARTED', jsonb_build_object('email', CAST(? AS text)), ?, ?, ?)
                ON CONFLICT (sso_issuer, sso_subject) WHERE auth_method = 'SSO' AND status IN ('STARTED', 'PENDING')
                DO UPDATE SET accepted_fields = EXCLUDED.accepted_fields, started_at = EXCLUDED.started_at
                    WHERE registration_attempt.status = 'STARTED'
                """, UUID.randomUUID(), RegistrationSecrets.hash(secrets.newToken()), verifiedEmail, identity.issuer(),
                identity.subject(), Timestamp.from(clock.instant()));
    }

    /** Finishes a registration that was interrupted after its form was sent, or asks for the form. */
    Next resume(ExternalIdentity identity) {
        Attempt attempt = directory.query(ATTEMPT + """
                 WHERE a.sso_issuer = ? AND a.sso_subject = ? AND a.auth_method = 'SSO'
                   AND a.status IN ('STARTED', 'PENDING')
                """, GoogleRegistration::attempt, identity.issuer(), identity.subject()).stream().findFirst()
                .orElseThrow(GoogleFailures::expired);
        if ("PENDING".equals(attempt.status())) return new Finished(finish(attempt));

        if (emailInUse(attempt.email())) throw GoogleFailures.emailInUse();
        // Only the hash is stored, so each verified return gets a new token and the earlier one stops working.
        String secret = secrets.newToken();
        Instant now = clock.instant();
        if (directory.update("""
                UPDATE registration_attempt SET attempt_token_hash = ?, started_at = ?
                 WHERE attempt_id = ? AND status = 'STARTED'
                """, RegistrationSecrets.hash(secret), Timestamp.from(now), attempt.id()) == 0) {
            throw GoogleFailures.expired();
        }
        return new FormRequired(attempt.id() + "." + secret, attempt.email(), now.plus(FORM_LIFETIME));
    }

    IssuedTokens submit(GoogleRegistrationForm form) {
        Attempt attempt = directoryTx.execute(status -> reserve(form));
        // A quick repeat of a submission that already succeeded only signs the user in.
        return "COMPLETE".equals(attempt.status()) ? signIn(attempt) : finish(attempt);
    }

    private Attempt reserve(GoogleRegistrationForm form) {
        Attempt attempt = lock(form.registrationToken());
        if ("COMPLETE".equals(attempt.status())) return attempt;
        if ("PENDING".equals(attempt.status())) {
            if (form.details().equals(attempt.details())) return attempt;
            throw new RegistrationFailure(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "Your earlier details are still being saved. Continue with Google again to finish.");
        }

        Details details = form.details();
        Reservation place = registrations.reservePlace(attempt.id(), details.countryOfResidence());
        if (!registrations.tryClaim(place.accountId(), "EMAIL", attempt.email())) throw GoogleFailures.emailInUse();
        if (directory.update("""
                INSERT INTO sso_identity (issuer, subject, account_id) VALUES (?, ?, ?) ON CONFLICT DO NOTHING
                """, attempt.identity().issuer(), attempt.identity().subject(), place.accountId()) == 0) {
            throw GoogleFailures.expired();
        }
        directory.update("""
                UPDATE registration_attempt SET status = 'PENDING', accepted_fields = accepted_fields
                    || jsonb_build_object('companyName', CAST(? AS text), 'address', CAST(? AS text),
                                          'countryOfResidence', CAST(? AS text), 'phone', CAST(? AS text))
                 WHERE attempt_id = ?
                """, details.companyName(), details.address(), details.countryOfResidence(), details.phone(), attempt.id());
        return new Attempt(attempt.id(), attempt.tokenHash(), "PENDING", attempt.expiresAt(), attempt.identity(),
                attempt.email(), details, place);
    }

    /** Safe to repeat: the shard creates the account once, and the directory is updated only while it is reserved. */
    private IssuedTokens finish(Attempt attempt) {
        Reservation place = attempt.place();
        registrations.shard(place.destination()).createExternal(attempt.id(), place.accountId(), attempt.email(),
                attempt.details());
        directoryTx.executeWithoutResult(status -> registrations.finish(attempt.id(), place.accountId()));
        return signIn(attempt);
    }

    private IssuedTokens signIn(Attempt attempt) {
        return sessions.signIn(attempt.identity()).orElseThrow(SessionFailures::unavailable);
    }

    private Attempt lock(String token) {
        int dot = token.indexOf('.');
        UUID id = dot < 0 ? null : RegistrationController.uuid(token.substring(0, dot));
        if (id == null) throw GoogleFailures.expired();
        // Read after the lock is held: a locking join could still show the attempt without the place it was just given.
        directory.query("SELECT 1 FROM registration_attempt WHERE attempt_id = ? FOR UPDATE", (rs, row) -> true, id);
        Attempt attempt = directory.query(ATTEMPT + "WHERE a.attempt_id = ? AND a.auth_method = 'SSO'",
                GoogleRegistration::attempt, id).stream().findFirst().orElseThrow(GoogleFailures::expired);
        if (!RegistrationSecrets.matches(attempt.tokenHash(), token.substring(dot + 1))
                || "CANCELLED".equals(attempt.status())
                || !clock.instant().isBefore(attempt.expiresAt())) {
            throw GoogleFailures.expired();
        }
        return attempt;
    }

    private boolean hasAccount(ExternalIdentity identity) {
        return Boolean.TRUE.equals(directory.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM sso_identity JOIN account_placement USING (account_id)
                                WHERE issuer = ? AND subject = ? AND status = 'PLACED')
                """, Boolean.class, identity.issuer(), identity.subject()));
    }

    private boolean emailInUse(String email) {
        return Boolean.TRUE.equals(directory.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM login_directory_entry WHERE identifier_type = 'EMAIL' AND identifier_value = ?)
                """, Boolean.class, email));
    }

    /** A form that was never sent holds no place, so its row and the email in it can simply go. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    void deleteAbandonedForms() {
        try {
            directory.update("""
                    DELETE FROM registration_attempt WHERE auth_method = 'SSO' AND status = 'STARTED' AND started_at <= ?
                    """, Timestamp.from(clock.instant().minus(FORM_LIFETIME)));
        } catch (DataAccessException e) {
            log.warn("Abandoned Google registrations could not be deleted");
        }
    }

    private static Attempt attempt(ResultSet rs, int row) throws SQLException {
        return new Attempt(rs.getObject("attempt_id", UUID.class), rs.getString("attempt_token_hash"),
                rs.getString("status"), tokenExpiry(rs),
                new ExternalIdentity(rs.getString("sso_issuer"), rs.getString("sso_subject")), rs.getString("email"),
                new Details(rs.getString("company_name"), rs.getString("address"), rs.getString("country"),
                        rs.getString("phone")),
                new Reservation(rs.getObject("account_id", UUID.class), rs.getString("destination_ref")));
    }

    private static Instant tokenExpiry(ResultSet rs) throws SQLException {
        if (!"COMPLETE".equals(rs.getString("status"))) return rs.getTimestamp("started_at").toInstant().plus(FORM_LIFETIME);
        Timestamp completed = rs.getTimestamp("completed_at");
        return completed == null ? Instant.MIN : completed.toInstant().plus(REPEAT_LIFETIME);
    }

    sealed interface Next permits Finished, FormRequired {}

    record Finished(IssuedTokens tokens) implements Next {}

    record FormRequired(String registrationToken, String email, Instant expiresAt) implements Next {}

    /** Details and place are empty until the form is sent. The details are deleted once the account exists. */
    private record Attempt(UUID id, String tokenHash, String status, Instant expiresAt, ExternalIdentity identity,
                           String email, Details details, Reservation place) {}
}
