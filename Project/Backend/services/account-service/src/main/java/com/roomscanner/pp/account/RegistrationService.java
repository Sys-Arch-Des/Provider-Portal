package com.roomscanner.pp.account;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.roomscanner.pp.account.RegistrationFailure.FieldError;

@Service
final class RegistrationService {
    private final JdbcTemplate directory;
    private final TransactionTemplate directoryTx;
    private final Map<String, AccountShard> shards;
    private final RegistrationSecrets secrets;

    RegistrationService(@Qualifier("directoryDataSource") DataSource directory,
                        @Qualifier("shard1DataSource") DataSource shard1,
                        @Qualifier("shard2DataSource") DataSource shard2,
                        RegistrationSecrets secrets, JavaMailSender smtp,
                        @Value("${account.registration.activation-base-url}") URI activationBaseUrl,
                        @Value("${account.registration.mail-from}") String mailFrom) {
        if (activationBaseUrl.getHost() == null || activationBaseUrl.getRawUserInfo() != null
                || activationBaseUrl.getRawQuery() != null || activationBaseUrl.getRawFragment() != null
                || !List.of("https", "http").contains(activationBaseUrl.getScheme())) {
            throw new IllegalArgumentException("Activation base URL must be an HTTP(S) URL without credentials or query");
        }
        this.directory = new JdbcTemplate(directory);
        directoryTx = new TransactionTemplate(new JdbcTransactionManager(directory));
        shards = Map.of(
                "shard-1", new AccountShard(shard1, secrets, smtp, activationBaseUrl, mailFrom),
                "shard-2", new AccountShard(shard2, secrets, smtp, activationBaseUrl, mailFrom));
        this.secrets = secrets;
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
            Placement existing = directory.query("""
                    SELECT p.account_id, s.destination_ref, p.status, a.attempt_token_hash,
                           a.accepted_fields->>'fingerprint' AS fingerprint
                      FROM registration_attempt a
                      JOIN account_placement p ON p.registration_attempt_id = a.attempt_id
                      JOIN shard s ON p.shard_id = s.shard_id
                     WHERE a.attempt_id = ? AND a.auth_method = 'LOCAL'
                    """, RegistrationService::mapPlacement, attemptId).stream().findFirst().orElse(null);
            if (existing == null || !keyHash.equals(existing.keyHash()) || !fingerprint.equals(existing.fingerprint())) {
                throw new RegistrationFailure(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                        "This registration attempt was already used for different details.");
            }
            return existing;
        }

        Route route = directory.query("""
                SELECT s.shard_id, s.destination_ref
                  FROM country c
                  LEFT JOIN residence_shard_map m ON m.country_code = c.country_code
                  LEFT JOIN shard s ON s.shard_id = m.shard_id OR (m.shard_id IS NULL AND s.is_default)
                 WHERE c.country_code = ?
                """, (rs, row) -> new Route(rs.getInt("shard_id"), rs.getString("destination_ref")),
                form.countryOfResidence()).stream().findFirst().orElseThrow(() -> RegistrationFailure.validation(
                        List.of(new FieldError("countryOfResidence", "Choose a country of residence from the list."))));
        shard(route.destination());

        UUID accountId = UUID.randomUUID();
        directory.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, ?, ?, 'RESERVED')
                """, accountId, route.shardId(), attemptId);
        claim(accountId, "EMAIL", "email", form.email());
        claim(accountId, "PHONE", "phone", form.phone());
        return new Placement(accountId, route.destination(), false, keyHash, fingerprint);
    }

    private void claim(UUID accountId, String type, String field, String value) {
        int inserted = directory.update("""
                INSERT INTO login_directory_entry (account_id, identifier_type, identifier_value, state)
                VALUES (?, ?, ?, 'RESERVED')
                ON CONFLICT (identifier_type, identifier_value) DO NOTHING
                """, accountId, type, value);
        if (inserted == 0) {
            throw new RegistrationFailure(HttpStatus.CONFLICT, "IDENTIFIER_IN_USE", "A sign-in identifier is already in use.",
                    List.of(new FieldError(field, "This " + field + " is already registered.")));
        }
    }

    private void finish(UUID attemptId, UUID accountId) {
        directory.update("UPDATE account_placement SET status = 'PLACED' WHERE account_id = ?", accountId);
        directory.update("UPDATE login_directory_entry SET state = 'CURRENT' WHERE account_id = ? AND state = 'RESERVED'",
                accountId);
        directory.update("UPDATE registration_attempt SET status = 'COMPLETE' WHERE attempt_id = ?", attemptId);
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

    private AccountShard shard(String destination) {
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
    record ResendResult(String status, UUID sendId) {}
    record ActivationLink(UUID accountId, int version, String token) {}
    enum ActivationResult { ACTIVE, ALREADY_ACTIVE, EXPIRED }
    private record Placement(UUID accountId, String destination, boolean placed, String keyHash, String fingerprint) {}
    private record Route(int shardId, String destination) {}
}
