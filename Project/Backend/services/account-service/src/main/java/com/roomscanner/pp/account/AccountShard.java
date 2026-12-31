package com.roomscanner.pp.account;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.roomscanner.pp.account.RegistrationService.ActivationLink;
import com.roomscanner.pp.account.RegistrationService.ActivationResult;

final class AccountShard {
    private static final Logger log = LoggerFactory.getLogger(AccountShard.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TransactionTemplate recoveryTx;
    private final RegistrationSecrets secrets;
    private final JavaMailSender smtp;
    private final URI activationBaseUrl;
    private final String mailFrom;
    private final ProviderProfileEvents profileEvents;

    AccountShard(DataSource source, RegistrationSecrets secrets, JavaMailSender smtp, URI activationBaseUrl,
                 String mailFrom, ProviderProfileEvents profileEvents) {
        jdbc = new JdbcTemplate(source);
        var transactions = new JdbcTransactionManager(source);
        tx = new TransactionTemplate(transactions);
        recoveryTx = new TransactionTemplate(transactions);
        recoveryTx.setTimeout(5);
        this.secrets = secrets;
        this.smtp = smtp;
        this.activationBaseUrl = activationBaseUrl;
        this.mailFrom = mailFrom;
        this.profileEvents = profileEvents;
    }

    void create(UUID attemptId, UUID accountId, RegistrationForm form) {
        tx.executeWithoutResult(transaction -> {
            if (!recordCreated(attemptId, accountId)) return;
            jdbc.update("""
                    INSERT INTO provider_account (account_id, company_name, address, country_of_residence, email,
                                                  phone, auth_method, password_hash, account_status)
                    VALUES (?, ?, ?, ?, ?, ?, 'LOCAL', ?, 'PENDING_ACTIVATION')
                    """, accountId, form.companyName(), form.address(), form.countryOfResidence(),
                    form.email(), form.phone(), secrets.hashPassword(form.password()));
            jdbc.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, 'SERVING')", accountId);
            createChallenge(accountId, 1);
            queue(accountId, 1, attemptId);
        });
    }

    /** Google already confirmed the email, so the account is active at once. It has no password and gets no email. */
    void createExternal(UUID attemptId, UUID accountId, String email, GoogleRegistrationForm.Details details) {
        tx.executeWithoutResult(transaction -> {
            if (!recordCreated(attemptId, accountId)) return;
            jdbc.update("""
                    INSERT INTO provider_account (account_id, company_name, address, country_of_residence, email,
                                                  phone, auth_method, account_status)
                    VALUES (?, ?, ?, ?, ?, ?, 'SSO', 'ACTIVE')
                    """, accountId, details.companyName(), details.address(), details.countryOfResidence(), email,
                    details.phone());
            jdbc.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, 'SERVING')", accountId);
            profileEvents.publish(jdbc, accountId);
        });
    }

    /** False if an earlier try already created the account. */
    private boolean recordCreated(UUID attemptId, UUID accountId) {
        int inserted = jdbc.update("""
                INSERT INTO shard_registration_outcome (attempt_id, account_id, outcome)
                VALUES (?, ?, 'CREATED') ON CONFLICT (attempt_id) DO NOTHING
                """, attemptId, accountId);
        if (inserted == 0 && registrationOutcome(attemptId, accountId) == RegistrationOutcome.CANCELLED) {
            throw RegistrationFailure.expiredAttempt();
        }
        return inserted == 1;
    }

    RegistrationOutcome reconcileRegistration(UUID attemptId, UUID accountId) {
        return recoveryTx.execute(transaction -> {
            // The primary key decides the winner between a delayed create and cancellation.
            jdbc.update("""
                    INSERT INTO shard_registration_outcome (attempt_id, account_id, outcome)
                    VALUES (?, ?, 'CANCELLED') ON CONFLICT (attempt_id) DO NOTHING
                    """, attemptId, accountId);
            return registrationOutcome(attemptId, accountId);
        });
    }

    private RegistrationOutcome registrationOutcome(UUID attemptId, UUID accountId) {
        return jdbc.query("""
                SELECT outcome FROM shard_registration_outcome
                 WHERE attempt_id = ? AND account_id = ?
                """, (rs, row) -> RegistrationOutcome.valueOf(rs.getString("outcome")),
                attemptId, accountId).stream().findFirst().orElseThrow(RegistrationFailure::unavailable);
    }

    enum RegistrationOutcome { CREATED, CANCELLED }

    List<PendingActivation> pendingRegistrationEmails(UUID after, int limit) {
        return jdbc.query("""
                SELECT s.account_id, s.send_id
                  FROM activation_send s
                  JOIN shard_registration_outcome o ON o.attempt_id = s.send_id AND o.account_id = s.account_id
                  JOIN activation_challenge c ON c.account_id = s.account_id AND c.version = s.version
                 WHERE o.outcome = 'CREATED' AND s.state IN ('QUEUED', 'UNCERTAIN')
                   AND s.attempt_count < 3 AND s.created_at <= now() - interval '1 minute'
                   AND c.state = 'CURRENT' AND c.expires_at > now()
                   AND (s.sending_until IS NULL OR s.sending_until <= now())
                   AND (CAST(? AS uuid) IS NULL OR s.send_id > ?)
                 ORDER BY s.send_id LIMIT ?
                """, (rs, row) -> new PendingActivation(rs.getObject("account_id", UUID.class),
                        rs.getObject("send_id", UUID.class)), after, after, limit);
    }

    record PendingActivation(UUID accountId, UUID attemptId) {}

    ActivationResult activate(ActivationLink link) {
        return tx.execute(transaction -> {
            Account account = lock(link.accountId());
            Challenge challenge = verifiedChallenge(link);
            if ("USED".equals(challenge.state()) && "ACTIVE".equals(account.status())) {
                return ActivationResult.ALREADY_ACTIVE;
            }
            if (!"CURRENT".equals(challenge.state()) || challenge.expired()) {
                if ("CURRENT".equals(challenge.state())) retire(link.accountId(), link.version(), "EXPIRED");
                return ActivationResult.EXPIRED;
            }
            jdbc.update("UPDATE provider_account SET account_status = 'ACTIVE', version = version + 1 WHERE account_id = ?",
                    link.accountId());
            retire(link.accountId(), link.version(), "USED");
            profileEvents.publish(jdbc, link.accountId());
            return ActivationResult.ACTIVE;
        });
    }

    UUID queueResend(UUID accountId, UUID requestId, ActivationLink link) {
        return tx.execute(transaction -> {
            Account account = lock(accountId);
            if (link != null) verifiedChallenge(link);
            UUID existing = jdbc.query("""
                    SELECT send_id FROM resend_request WHERE account_id = ? AND request_id = ?
                    """, (rs, row) -> rs.getObject("send_id", UUID.class), accountId, requestId).stream()
                    .findFirst().orElse(null);
            if (existing != null) return existing;
            if ("ACTIVE".equals(account.status())) return null;

            Challenge latest = challenges(accountId, null).stream().findFirst()
                    .orElseThrow(RegistrationFailure::invalidLink);
            if (link != null && link.version() != latest.version()) {
                throw new RegistrationFailure(HttpStatus.GONE, "ACTIVATION_LINK_REPLACED",
                        "A newer activation link has already been sent.");
            }
            if (latest.cooldown()) {
                throw new RegistrationFailure(HttpStatus.TOO_MANY_REQUESTS, "RESEND_COOLDOWN",
                        "Wait one minute between activation emails.");
            }

            int version = latest.version();
            if (latest.expired() || !"CURRENT".equals(latest.state())) {
                if ("CURRENT".equals(latest.state())) retire(accountId, version, "EXPIRED");
                version++;
                createChallenge(accountId, version);
            } else {
                jdbc.update("""
                        UPDATE activation_challenge SET next_resend_at = now() + interval '1 minute'
                         WHERE account_id = ? AND version = ?
                        """, accountId, version);
            }
            UUID sendId = UUID.randomUUID();
            queue(accountId, version, sendId);
            jdbc.update("INSERT INTO resend_request (account_id, request_id, send_id) VALUES (?, ?, ?)",
                    accountId, requestId, sendId);
            return sendId;
        });
    }

    String deliver(UUID accountId, UUID sendId) {
        return deliver(accountId, sendId, false);
    }

    void retryRegistrationEmail(PendingActivation pending) {
        deliver(pending.accountId(), pending.attemptId(), true);
    }

    /**
     * Sends the email with no transaction open, so a slow mail server holds no database connection and no lock.
     * {@code sending_until} keeps others from sending the same email meanwhile.
     */
    private String deliver(UUID accountId, UUID sendId, boolean background) {
        // A request whose email another request is sending waits for the result. It holds no connection meanwhile.
        long giveUp = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        Claim claim = claim(accountId, sendId, background);
        while (claim.result() == ClaimResult.TAKEN && !background && System.nanoTime() < giveUp) {
            pause();
            claim = claim(accountId, sendId, false);
        }
        return switch (claim.result()) {
            case NOTHING_TO_SEND -> claim.account().status();
            case TAKEN -> throw RegistrationFailure.unavailable();
            case CLAIMED -> {
                boolean accepted = send(claim.account(), accountId, claim.send(), claim.token());
                yield recordResult(sendId, claim.send().attemptCount(), accepted);
            }
        };
    }

    private Claim claim(UUID accountId, UUID sendId, boolean background) {
        return tx.execute(transaction -> {
            Account account = lock(accountId);
            Send pending = jdbc.query("""
                    SELECT s.state, s.version, c.state AS challenge_state, c.expires_at <= now() AS expired,
                           c.encrypted_message, s.attempt_count, coalesce(s.sending_until > now(), false) AS sending
                      FROM activation_send s
                      JOIN activation_challenge c ON (c.account_id, c.version) = (s.account_id, s.version)
                     WHERE s.account_id = ? AND s.send_id = ?
                    """, (rs, row) -> new Send(rs.getString("state"), rs.getInt("version"),
                    rs.getString("challenge_state"), rs.getBoolean("expired"), rs.getBytes("encrypted_message"),
                    rs.getInt("attempt_count"), rs.getBoolean("sending")),
                    accountId, sendId).stream().findFirst().orElseThrow(RegistrationFailure::unavailable);
            if ("ACCEPTED".equals(pending.state()) || "RETIRED".equals(pending.state())) {
                return new Claim(ClaimResult.NOTHING_TO_SEND, account, pending, null);
            }
            if (pending.sending()) return new Claim(ClaimResult.TAKEN, account, pending, null);
            if (background && pending.attemptCount() >= 3) {
                return new Claim(ClaimResult.NOTHING_TO_SEND, account, pending, null);
            }
            if (!"CURRENT".equals(pending.challengeState()) || pending.expired()) {
                jdbc.update("UPDATE activation_send SET state = 'RETIRED' WHERE send_id = ?", sendId);
                return new Claim(ClaimResult.NOTHING_TO_SEND, account, pending, null);
            }
            // Before the attempt is counted: with a missing or changed key nothing can be sent.
            String token = secrets.decrypt(accountId, pending.version(), pending.encryptedToken());
            jdbc.update("""
                    UPDATE activation_send SET attempt_count = attempt_count + 1,
                        sending_until = now() + interval '1 minute'
                     WHERE send_id = ?
                    """, sendId);
            return new Claim(ClaimResult.CLAIMED, account, pending, token);
        });
    }

    /** The account's status if the email was accepted or is no longer needed, otherwise a retryable failure. */
    private String recordResult(UUID sendId, int earlierAttempts, boolean accepted) {
        Outcome outcome = tx.execute(transaction -> {
            // The account may have been activated meanwhile, or this attempt may have lost its claim to a newer one,
            // which only an accepted email may end.
            jdbc.update("""
                    UPDATE activation_send SET state = ?, sending_until = NULL,
                        accepted_at = CASE WHEN ? THEN now() ELSE NULL END
                     WHERE send_id = ? AND state IN ('QUEUED', 'UNCERTAIN') AND (? OR attempt_count = ?)
                    """, accepted ? "ACCEPTED" : "UNCERTAIN", accepted, sendId, accepted, earlierAttempts + 1);
            // No row: the account was activated and has moved to another shard. The retry finds it there.
            return jdbc.query("""
                    SELECT a.account_status, s.state IN ('ACCEPTED', 'RETIRED') AS settled
                      FROM activation_send s JOIN provider_account a ON a.account_id = s.account_id
                     WHERE s.send_id = ?
                    """, (rs, row) -> new Outcome(rs.getString("account_status"), rs.getBoolean("settled")), sendId)
                    .stream().findFirst().orElseThrow(RegistrationFailure::unavailable);
        });
        if (!outcome.settled()) throw RegistrationFailure.unavailable();
        return outcome.accountStatus();
    }

    private static void pause() {
        try {
            Thread.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw RegistrationFailure.unavailable();
        }
    }

    private boolean send(Account account, UUID accountId, Send pending, String token) {
        String link = UriComponentsBuilder.fromUri(activationBaseUrl).path("/activate")
                .queryParam("accountId", accountId).queryParam("version", pending.version()).queryParam("token", token)
                .build().toUriString();
        var mail = new SimpleMailMessage();
        mail.setFrom(mailFrom);
        mail.setTo(account.email());
        mail.setSubject("Activate your Provider Portal account");
        mail.setText("Open this link and confirm activation within 24 hours:\n" + link);
        try {
            smtp.send(mail);
            return true;
        } catch (MailException e) {
            // An SMTP failure can follow acceptance. A retry uses the same challenge.
            // Only the types are logged, because the messages can hold the recipient's address.
            log.warn("Activation email for account {} was not sent: {}", accountId, types(e));
            return false;
        }
    }

    /** The failure and its root cause, for example "MailSendException, SocketTimeoutException". */
    private static String types(MailException failure) {
        Throwable cause = failure instanceof MailSendException send && send.getMessageExceptions().length > 0
                ? send.getMessageExceptions()[0] : failure;
        String type = failure.getClass().getSimpleName();
        String root = NestedExceptionUtils.getMostSpecificCause(cause).getClass().getSimpleName();
        return type.equals(root) ? type : type + ", " + root;
    }

    private Account lock(UUID accountId) {
        return jdbc.query("""
                SELECT email, account_status FROM provider_account WHERE account_id = ? FOR UPDATE
                """, (rs, row) -> new Account(rs.getString("email"), rs.getString("account_status")), accountId).stream()
                .findFirst().orElseThrow(RegistrationFailure::invalidLink);
    }

    private Challenge verifiedChallenge(ActivationLink link) {
        Challenge challenge = challenges(link.accountId(), link.version()).stream().findFirst()
                .orElseThrow(RegistrationFailure::invalidLink);
        if (!RegistrationSecrets.matches(challenge.hash(), link.token())) throw RegistrationFailure.invalidLink();
        return challenge;
    }

    private List<Challenge> challenges(UUID accountId, Integer version) {
        return jdbc.query("""
                SELECT version, state, token_hash, expires_at <= now() AS expired,
                       coalesce(next_resend_at > now(), false) AS cooldown FROM activation_challenge
                 WHERE account_id = ? AND (CAST(? AS integer) IS NULL OR version = ?)
                 ORDER BY version DESC LIMIT 1
                """, (rs, row) -> new Challenge(rs.getInt("version"), rs.getString("state"),
                rs.getString("token_hash"), rs.getBoolean("expired"), rs.getBoolean("cooldown")),
                accountId, version, version);
    }

    private void createChallenge(UUID accountId, int version) {
        String token = secrets.newToken();
        jdbc.update("""
                INSERT INTO activation_challenge (account_id, version, token_hash, state, expires_at,
                                                   encrypted_message, next_resend_at)
                VALUES (?, ?, ?, 'CURRENT', now() + interval '24 hours', ?, now() + interval '1 minute')
                """, accountId, version, RegistrationSecrets.hash(token), secrets.encrypt(accountId, version, token));
    }

    private void queue(UUID accountId, int version, UUID sendId) {
        jdbc.update("""
                INSERT INTO activation_send (send_id, account_id, version, state) VALUES (?, ?, ?, 'QUEUED')
                """, sendId, accountId, version);
    }

    private void retire(UUID accountId, int version, String state) {
        jdbc.update("""
                UPDATE activation_challenge SET state = ?, encrypted_message = NULL WHERE account_id = ? AND version = ?
                """, state, accountId, version);
        jdbc.update("""
                UPDATE activation_send SET state = 'RETIRED'
                 WHERE account_id = ? AND version = ? AND state IN ('QUEUED', 'UNCERTAIN')
                """, accountId, version);
    }

    private record Account(String email, String status) {}
    private record Challenge(int version, String state, String hash, boolean expired, boolean cooldown) {}
    private record Send(String state, int version, String challengeState, boolean expired, byte[] encryptedToken,
                        int attemptCount, boolean sending) {}
    private enum ClaimResult { CLAIMED, TAKEN, NOTHING_TO_SEND }
    private record Claim(ClaimResult result, Account account, Send send, String token) {}
    private record Outcome(String accountStatus, boolean settled) {}
}
