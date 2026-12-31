package com.roomscanner.pp.account;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import com.roomscanner.pp.account.RegistrationFailure.FieldError;

@Service
final class RegistrationService {
    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);
    private static final int RECOVERY_BATCH_SIZE = 20;
    private static final int DELIVERY_BATCH_SIZE = 10;

    private final JdbcTemplate directory;
    private final TransactionTemplate directoryTx;
    private final Map<String, AccountShard> shards;
    private final RegistrationSecrets secrets;
    private final Clock clock;
    private UUID recoveryCursor;
    private final Map<String, UUID> deliveryCursors = new HashMap<>();

    RegistrationService(@Qualifier("directoryDataSource") DataSource directory,
                        AccountShardDataSources accountShards,
                        RegistrationSecrets secrets, JavaMailSender smtp, Clock clock,
                        ProviderProfileEvents profileEvents,
                        @Value("${account.registration.activation-base-url}") URI activationBaseUrl,
                        @Value("${account.registration.mail-from}") String mailFrom) {
        if (activationBaseUrl.getHost() == null || activationBaseUrl.getRawUserInfo() != null
                || activationBaseUrl.getRawQuery() != null || activationBaseUrl.getRawFragment() != null
                || !List.of("https", "http").contains(activationBaseUrl.getScheme())) {
            throw new IllegalArgumentException("Activation base URL must be an HTTP(S) URL without credentials or query");
        }
        this.directory = new JdbcTemplate(directory);
        directoryTx = new TransactionTemplate(new JdbcTransactionManager(directory));
        var stores = new HashMap<String, AccountShard>();
        accountShards.byDestination().forEach((destination, source) ->
                stores.put(destination, new AccountShard(source, secrets, smtp, activationBaseUrl, mailFrom,
                        profileEvents)));
        shards = Map.copyOf(stores);
        this.secrets = secrets;
        this.clock = clock;
    }

    RegistrationResult register(UUID key, RegistrationForm form) {
        String keyHash = RegistrationSecrets.hash(key.toString());
        UUID attemptId = UUID.nameUUIDFromBytes(keyHash.getBytes(StandardCharsets.US_ASCII));
        String fingerprint = secrets.fingerprint(form);
        Placement placement = directoryTx.execute(status -> reserve(attemptId, keyHash, fingerprint, form));
        AccountShard shard = shard(placement.destination());

        if (!placement.placed()) {
            shard.create(attemptId, placement.accountId(), form);
            directoryTx.executeWithoutResult(status -> finish(attemptId, placement.accountId()));
        }
        String state = shard.deliver(placement.accountId(), attemptId);
        return new RegistrationResult(placement.accountId(), state);
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    synchronized void recoverRegistrations() {
        List<ReservedPlacement> pending = directory.query("""
                SELECT p.registration_attempt_id, p.account_id, s.destination_ref
                  FROM account_placement p
                  JOIN registration_attempt a ON a.attempt_id = p.registration_attempt_id
                  JOIN shard s ON s.shard_id = p.shard_id
                 WHERE p.status = 'RESERVED' AND a.status = 'PENDING'
                   AND p.reserved_at <= now() - interval '15 minutes'
                   AND (CAST(? AS uuid) IS NULL OR p.account_id > ?)
                 ORDER BY p.account_id LIMIT ?
                """, (rs, row) -> new ReservedPlacement(rs.getObject("registration_attempt_id", UUID.class),
                        rs.getObject("account_id", UUID.class), rs.getString("destination_ref")),
                recoveryCursor, recoveryCursor, RECOVERY_BATCH_SIZE);
        // Advance even if this batch includes an unreachable shard, so other accounts still make progress.
        recoveryCursor = pending.size() == RECOVERY_BATCH_SIZE ? pending.getLast().accountId() : null;
        var unavailableShards = new HashSet<String>();
        for (ReservedPlacement placement : pending) {
            if (unavailableShards.contains(placement.destination())) continue;
            AccountShard.RegistrationOutcome outcome;
            try {
                outcome = shard(placement.destination()).reconcileRegistration(placement.attemptId(), placement.accountId());
            } catch (DataAccessException | TransactionException | RegistrationFailure failure) {
                unavailableShards.add(placement.destination());
                log.warn("Registration recovery could not read shard {}", placement.destination());
                continue;
            }

            // A successful return from reconcileRegistration means the shard outcome committed first.
            if (outcome == AccountShard.RegistrationOutcome.CANCELLED) {
                directoryTx.executeWithoutResult(status -> release(placement));
            } else {
                directoryTx.executeWithoutResult(status -> finish(placement.attemptId(), placement.accountId()));
            }
        }
        // The durable initial sends are also scanned after directory finalization so a process exit
        // between that commit and SMTP delivery leaves recoverable work.
        shards.forEach((destination, shard) -> {
            if (!unavailableShards.contains(destination)) retryActivationDelivery(destination, shard);
        });
    }

    private void retryActivationDelivery(String destination, AccountShard shard) {
        List<AccountShard.PendingActivation> pending;
        try {
            pending = shard.pendingRegistrationEmails(deliveryCursors.get(destination), DELIVERY_BATCH_SIZE);
        } catch (DataAccessException failure) {
            log.warn("Registration delivery recovery could not read shard {}", destination);
            return;
        }
        if (pending.size() == DELIVERY_BATCH_SIZE) deliveryCursors.put(destination, pending.getLast().attemptId());
        else deliveryCursors.remove(destination);
        for (AccountShard.PendingActivation send : pending) {
            if (!placedForDelivery(send, destination)) continue;
            try {
                shard.retryRegistrationEmail(send);
            } catch (RuntimeException failure) {
                // Any failure, such as a link that a changed key cannot read, so that the next emails are still sent.
                log.warn("Activation delivery is pending for registration {}: {}", send.attemptId(),
                        failure.getClass().getSimpleName());
            }
        }
    }

    private boolean placedForDelivery(AccountShard.PendingActivation send, String destination) {
        return Boolean.TRUE.equals(directory.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM account_placement p JOIN shard s ON s.shard_id = p.shard_id
                     WHERE p.account_id = ? AND p.registration_attempt_id = ? AND p.status = 'PLACED'
                       AND s.destination_ref = ?
                )
                """, Boolean.class, send.accountId(), send.attemptId(), destination));
    }

    ActivationResult activate(ActivationLink link) {
        Placement placement = findPlaced(link.accountId());
        ActivationResult result = shard(placement.destination()).activate(link);
        if (result == ActivationResult.EXPIRED) {
            throw new RegistrationFailure(HttpStatus.GONE, "ACTIVATION_LINK_EXPIRED",
                    "This activation link expired. Request a new email.");
        }
        return result;
    }

    ResendResult resend(UUID accountId, UUID requestId, UUID registrationKey, ActivationLink link) {
        secrets.requireConfigured();
        Placement placement = findPlaced(accountId);
        if (registrationKey != null && !RegistrationSecrets.matches(placement.keyHash(), registrationKey.toString())) {
            throw RegistrationFailure.invalidLink();
        }
        AccountShard shard = shard(placement.destination());
        UUID sendId = shard.queueResend(accountId, requestId, link);
        String state = sendId == null ? "ACTIVE" : shard.deliver(accountId, sendId);
        return new ResendResult(state, sendId);
    }

    private Placement reserve(UUID attemptId, String keyHash, String fingerprint, RegistrationForm form) {
        int inserted = directory.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status, accepted_fields)
                VALUES (?, ?, 'LOCAL', 'PENDING', jsonb_build_object('fingerprint', CAST(? AS text)))
                ON CONFLICT (attempt_id) DO NOTHING
                """, attemptId, keyHash, fingerprint);
        if (inserted == 0) {
            PreviousAttempt previous = directory.query("""
                    SELECT a.status AS attempt_status, p.account_id, s.destination_ref, p.status, a.attempt_token_hash,
                           a.accepted_fields->>'fingerprint' AS fingerprint
                      FROM registration_attempt a
                      LEFT JOIN account_placement p ON p.registration_attempt_id = a.attempt_id
                      LEFT JOIN shard s ON p.shard_id = s.shard_id
                     WHERE a.attempt_id = ? AND a.auth_method = 'LOCAL'
                    """, (rs, row) -> new PreviousAttempt(rs.getString("attempt_status"), mapPlacement(rs, row)),
                    attemptId).stream().findFirst().orElse(null);
            if (previous != null && keyHash.equals(previous.placement().keyHash())
                    && "CANCELLED".equals(previous.status())) {
                throw RegistrationFailure.expiredAttempt();
            }
            if (previous == null || previous.placement().accountId() == null
                    || !keyHash.equals(previous.placement().keyHash())
                    || !fingerprint.equals(previous.placement().fingerprint())) {
                throw new RegistrationFailure(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                        "This registration attempt was already used for different details.");
            }
            return previous.placement();
        }

        Reservation place = reservePlace(attemptId, form.countryOfResidence());
        claim(place.accountId(), "EMAIL", "email", form.email());
        claim(place.accountId(), "PHONE", "phone", form.phone());
        return new Placement(place.accountId(), place.destination(), false, keyHash, fingerprint);
    }

    /** Runs in the caller's directory transaction, together with its claims. */
    Reservation reservePlace(UUID attemptId, String countryOfResidence) {
        Route route = directory.query("""
                SELECT s.shard_id, s.destination_ref
                  FROM country c
                  LEFT JOIN residence_shard_map m ON m.country_code = c.country_code
                  LEFT JOIN shard s ON s.shard_id = m.shard_id OR (m.shard_id IS NULL AND s.is_default)
                 WHERE c.country_code = ?
                """, (rs, row) -> new Route(rs.getInt("shard_id"), rs.getString("destination_ref")),
                countryOfResidence).stream().findFirst().orElseThrow(() -> RegistrationFailure.validation(
                        List.of(new FieldError("countryOfResidence", "Choose a country of residence from the list."))));
        shard(route.destination());

        UUID accountId = UUID.randomUUID();
        directory.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, ?, ?, 'RESERVED')
                """, accountId, route.shardId(), attemptId);
        return new Reservation(accountId, route.destination());
    }

    private void claim(UUID accountId, String type, String field, String value) {
        if (!tryClaim(accountId, type, value)) {
            throw new RegistrationFailure(HttpStatus.CONFLICT, "IDENTIFIER_IN_USE", "A sign-in identifier is already in use.",
                    List.of(new FieldError(field, "This " + field + " is already registered.")));
        }
    }

    boolean tryClaim(UUID accountId, String type, String value) {
        return directory.update("""
                INSERT INTO login_directory_entry (account_id, identifier_type, identifier_value, state)
                VALUES (?, ?, ?, 'RESERVED')
                ON CONFLICT (identifier_type, identifier_value) DO NOTHING
                """, accountId, type, value) == 1;
    }

    void finish(UUID attemptId, UUID accountId) {
        if (directory.update("""
                UPDATE account_placement SET status = 'PLACED'
                 WHERE account_id = ? AND registration_attempt_id = ? AND status = 'RESERVED'
                """, accountId, attemptId) == 1) {
            directory.update("""
                    UPDATE login_directory_entry SET state = 'CURRENT' WHERE account_id = ? AND state = 'RESERVED'
                    """, accountId);
            directory.update("""
                    UPDATE registration_attempt SET status = 'COMPLETE', completed_at = ?, pending_password_hash = NULL,
                           accepted_fields = CASE WHEN auth_method = 'LOCAL' THEN accepted_fields END
                     WHERE attempt_id = ?
                    """, Timestamp.from(clock.instant()), attemptId);
        }
    }

    private void release(ReservedPlacement placement) {
        boolean stillReserved = !directory.query("""
                SELECT 1 FROM account_placement
                 WHERE account_id = ? AND registration_attempt_id = ? AND status = 'RESERVED' FOR UPDATE
                """, (rs, row) -> true, placement.accountId(), placement.attemptId()).isEmpty();
        if (!stillReserved) return;

        directory.update("DELETE FROM login_directory_entry WHERE account_id = ? AND state = 'RESERVED'",
                placement.accountId());
        directory.update("DELETE FROM sso_identity WHERE account_id = ?", placement.accountId());
        directory.update("DELETE FROM account_placement WHERE account_id = ?", placement.accountId());
        directory.update("""
                UPDATE registration_attempt
                   SET status = 'CANCELLED', accepted_fields = NULL, pending_password_hash = NULL
                 WHERE attempt_id = ?
                """, placement.attemptId());
    }

    private Placement findPlaced(UUID accountId) {
        return directory.query("""
                SELECT p.account_id, s.destination_ref, p.status, a.attempt_token_hash,
                       a.accepted_fields->>'fingerprint' AS fingerprint
                  FROM account_placement p
                  JOIN shard s ON s.shard_id = p.shard_id
                  JOIN registration_attempt a ON a.attempt_id = p.registration_attempt_id
                 WHERE p.account_id = ? AND p.status = 'PLACED' AND a.auth_method = 'LOCAL'
                """, RegistrationService::mapPlacement, accountId).stream().findFirst()
                .orElseThrow(RegistrationFailure::invalidLink);
    }

    AccountShard shard(String destination) {
        AccountShard shard = destination == null ? null : shards.get(destination);
        if (shard == null) throw RegistrationFailure.unavailable();
        return shard;
    }

    private static Placement mapPlacement(ResultSet rs, int row) throws SQLException {
        return new Placement(rs.getObject("account_id", UUID.class), rs.getString("destination_ref"),
                "PLACED".equals(rs.getString("status")), rs.getString("attempt_token_hash"),
                rs.getString("fingerprint"));
    }

    record RegistrationResult(UUID accountId, String status) {}
    record Reservation(UUID accountId, String destination) {}
    record ResendResult(String status, UUID sendId) {}
    record ActivationLink(UUID accountId, int version, String token) {}
    enum ActivationResult { ACTIVE, ALREADY_ACTIVE, EXPIRED }
    private record Placement(UUID accountId, String destination, boolean placed, String keyHash, String fingerprint) {}
    private record PreviousAttempt(String status, Placement placement) {}
    private record ReservedPlacement(UUID attemptId, UUID accountId, String destination) {}
    private record Route(int shardId, String destination) {}
}
