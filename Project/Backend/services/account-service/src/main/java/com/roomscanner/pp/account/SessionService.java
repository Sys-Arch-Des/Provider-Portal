package com.roomscanner.pp.account;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import com.roomscanner.pp.account.LoginRouteResolver.Route;
import com.roomscanner.pp.account.SessionTokens.Access;
import com.roomscanner.pp.account.SessionTokens.Refresh;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
final class SessionService {
    static final Duration ACCESS_LIFETIME = Duration.ofMinutes(15);
    static final Duration REFRESH_LIFETIME = Duration.ofDays(7);

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    private final CredentialLookup credentials;
    private final PasswordLockout lockout;
    private final SessionTokens tokens;
    private final RevocationStore revocations;
    private final AccountShardTransactions shards;
    private final JdbcTemplate directory;
    private final Clock clock;

    SessionService(CredentialLookup credentials, PasswordLockout lockout, SessionTokens tokens,
                   RevocationStore revocations, AccountShardTransactions shards,
                   @Qualifier("directoryDataSource") DataSource directory, Clock clock) {
        this.credentials = credentials;
        this.lockout = lockout;
        this.tokens = tokens;
        this.revocations = revocations;
        this.shards = shards;
        this.directory = new JdbcTemplate(directory);
        this.clock = clock;
    }

    IssuedTokens signIn(String identifier, String password) {
        tokens.requireConfigured();
        return switch (credentials.verify(identifier, password)) {
            // The block is checked in the transaction that saves the session, after any earlier failure has committed.
            case CredentialLookup.Authenticated account -> lockout.unlessBlocked(account.route(),
                    shard -> start(shard, account.route().accountId(), account.role(), null))
                    .orElseThrow(SessionFailures::signInRejected);
            case CredentialLookup.IncorrectPassword account -> {
                lockout.recordFailure(account.route());
                throw SessionFailures.signInRejected();
            }
            case CredentialLookup.Rejected ignored -> throw SessionFailures.signInRejected();
        };
    }

    /** Starts a session for the completed account of an external identity. Empty if there is none. */
    Optional<IssuedTokens> signIn(ExternalIdentity identity) {
        tokens.requireConfigured();
        return directory.query("""
                SELECT placement.account_id, shard.destination_ref
                  FROM sso_identity
                  JOIN account_placement placement USING (account_id)
                  JOIN shard USING (shard_id)
                 WHERE sso_identity.issuer = ? AND sso_identity.subject = ? AND placement.status = 'PLACED'
                """, (rs, row) -> new Route(rs.getObject("account_id", UUID.class), rs.getString("destination_ref")),
                identity.issuer(), identity.subject()).stream().findFirst()
                .flatMap(route -> shards.on(route.destinationRef(),
                        shard -> lockExternalAccount(shard, route.accountId())
                                .map(role -> start(shard, route.accountId(), role, identity))));
    }

    IssuedTokens refresh(String refreshToken) {
        Refresh credential = tokens.readRefresh(refreshToken).orElseThrow(SessionFailures::invalidSession);
        Placement placement = placement(credential.accountId());
        Rotation rotation = shards.on(placement.destination(),
                shard -> rotate(shard, credential, placement.identity()));
        return switch (rotation) {
            case Rotated rotated -> rotated.issued();
            case Reused reused -> {
                markReusedSession(credential.sessionId(), reused.latestAccessExpiry());
                throw SessionFailures.invalidSession();
            }
            case Refused ignored -> throw SessionFailures.invalidSession();
        };
    }

    void logout(String refreshToken) {
        Refresh credential = tokens.readRefresh(refreshToken).orElseThrow(SessionFailures::invalidSession);
        // Any refresh token of the session may end it, including one that was already rotated.
        Instant latestAccessExpiry = shards.on(placement(credential.accountId()).destination(), shard -> {
            SavedSession session = lockSession(shard, credential).orElseThrow(SessionFailures::invalidSession);
            saveRevocation(shard, credential.sessionId());
            return session.latestAccessExpiresAt();
        });
        // The logout is already saved. If this write fails, the caller gets 503 and a repeated logout writes it again.
        revocations.revokeSession(credential.sessionId(), latestAccessExpiry);
    }

    /**
     * Accepts an access token only if neither Redis nor the saved session has ended it. Also during an account move:
     * the shard the placement names holds the session, and nothing can change it until the move ends.
     */
    Access authenticate(String accessToken) {
        Access access = tokens.readAccess(accessToken).orElseThrow(SessionFailures::invalidSession);
        if (revocations.isRevoked(access.sessionId(), access.tokenId())) throw SessionFailures.invalidSession();
        SavedSession session = shards.on(placement(access.accountId()).destination(),
                shard -> findSession(shard, access.sessionId(), access.accountId(), ""))
                .orElseThrow(SessionFailures::invalidSession);
        // The saved refresh token was issued with this access token's ID, so an access token that a refresh replaced no
        // longer matches, also when its Redis marker is lost.
        if (session.revoked() || !RegistrationSecrets.matches(session.refreshHash(), access.tokenId().toString())) {
            throw SessionFailures.invalidSession();
        }
        return access;
    }

    /** Password blocks do not apply here. The locks keep the account in place until its session is saved. */
    private static Optional<String> lockExternalAccount(JdbcTemplate shard, UUID accountId) {
        return shard.query("""
                SELECT account.role, account.auth_method, guard.mode
                  FROM provider_account account
                  JOIN shard_account_guard guard USING (account_id)
                 WHERE account.account_id = ?
                   FOR SHARE
                """, (rs, row) -> {
                    if (!"SERVING".equals(rs.getString("mode"))) throw SessionFailures.unavailable();
                    // A password account is never opened. The shard keeps every SSO account active.
                    return "SSO".equals(rs.getString("auth_method"))
                            ? Optional.of(rs.getString("role")) : Optional.<String>empty();
                }, accountId).stream().findFirst()
                // The account moved after its shard was read. The next try finds the new shard.
                .orElseThrow(SessionFailures::unavailable);
    }

    private IssuedTokens start(JdbcTemplate shard, UUID accountId, String role, ExternalIdentity identity) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        IssuedTokens issued = issue(UUID.randomUUID(), accountId, role, identity, now,
                now.plus(REFRESH_LIFETIME));
        shard.update("""
                INSERT INTO app_session (session_id, account_id, auth_method, issued_at, refresh_secret_hash,
                    refresh_expires_at, latest_access_expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, issued.access().sessionId(), accountId, identity == null ? "LOCAL" : "SSO",
                Timestamp.from(now), hash(issued.refresh()),
                Timestamp.from(issued.refresh().expiresAt()), Timestamp.from(issued.access().expiresAt()));
        return issued;
    }

    private Rotation rotate(JdbcTemplate shard, Refresh credential, ExternalIdentity identity) {
        SavedSession session = lockSession(shard, credential).orElse(null);
        if (session == null || session.revoked()) return new Refused();
        if (!RegistrationSecrets.matches(session.refreshHash(), credential.tokenId().toString())) {
            // Only an earlier token of this session can get here. Someone holds a copy, so end the session for both.
            log.warn("Rotated refresh token was reused. Ending session {}", credential.sessionId());
            saveRevocation(shard, credential.sessionId());
            return new Reused(session.latestAccessExpiresAt());
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        IssuedTokens issued = issue(credential.sessionId(), credential.accountId(), session.role(), identity,
                now, credential.expiresAt());
        shard.update("""
                UPDATE app_session SET refresh_secret_hash = ?, latest_access_expires_at = ? WHERE session_id = ?
                """, hash(issued.refresh()), Timestamp.from(issued.access().expiresAt()), credential.sessionId());
        // Written before the commit. If Redis is unavailable, the rotation rolls back and the refresh token still works.
        revocations.revokeAccess(credential.accessTokenId(), session.latestAccessExpiresAt());
        return new Rotated(issued);
    }

    private void markReusedSession(UUID sessionId, Instant latestAccessExpiry) {
        try {
            revocations.revokeSession(sessionId, latestAccessExpiry);
        } catch (DataAccessException e) {
            // The saved revocation already ends the session, and the old token may never be sent again to retry this.
            log.warn("Could not write the revocation marker for session {}. Its saved revocation still applies", sessionId);
        }
    }

    private IssuedTokens issue(UUID sessionId, UUID accountId, String role, ExternalIdentity identity, Instant now,
                               Instant refreshDeadline) {
        Instant accessExpiry = now.plus(ACCESS_LIFETIME);
        // Access never outlives the session's refresh deadline, so logout always covers a usable access token.
        if (accessExpiry.isAfter(refreshDeadline)) accessExpiry = refreshDeadline;
        UUID pair = UUID.randomUUID(); // both tokens have the same ID, see authenticate
        var access = new Access(pair, sessionId, accountId, role, identity, accessExpiry);
        var refresh = new Refresh(pair, sessionId, accountId, pair, refreshDeadline);
        return new IssuedTokens(access, tokens.encrypt(access), refresh, tokens.encrypt(refresh));
    }

    private Placement placement(UUID accountId) {
        return directory.query("""
                SELECT shard.destination_ref, identity.issuer, identity.subject
                  FROM account_placement placement
                  JOIN shard USING (shard_id)
                  LEFT JOIN sso_identity identity USING (account_id)
                 WHERE account_id = ? AND placement.status = 'PLACED'
                """, (rs, row) -> new Placement(rs.getString("destination_ref"), rs.getString("issuer") == null ? null
                : new ExternalIdentity(rs.getString("issuer"), rs.getString("subject"))), accountId).stream().findFirst()
                .orElseThrow(SessionFailures::invalidSession);
    }

    private static Optional<SavedSession> lockSession(JdbcTemplate shard, Refresh credential) {
        // The guard first, like the clean-up of an account move, so the two never deadlock.
        shard.queryForList("SELECT mode FROM shard_account_guard WHERE account_id = ? FOR SHARE", String.class,
                credential.accountId());
        var session = findSession(shard, credential.sessionId(), credential.accountId(), "FOR UPDATE OF session");
        // An account being moved between shards keeps its session as it is. The caller can retry when the move ends.
        if (session.isPresent() && !session.get().serving()) throw SessionFailures.unavailable();
        return session;
    }

    private static Optional<SavedSession> findSession(JdbcTemplate shard, UUID sessionId, UUID accountId, String lock) {
        Optional<SavedSession> found = shard.query("""
                SELECT account.role, guard.mode, session.refresh_secret_hash,
                       session.revoked_at IS NOT NULL AS revoked, session.latest_access_expires_at
                  FROM app_session session
                  JOIN provider_account account USING (account_id)
                  JOIN shard_account_guard guard USING (account_id)
                 WHERE session.session_id = ? AND account_id = ?
                """ + lock, (rs, row) -> new SavedSession(rs.getString("role"), "SERVING".equals(rs.getString("mode")),
                rs.getString("refresh_secret_hash"), rs.getBoolean("revoked"),
                rs.getTimestamp("latest_access_expires_at").toInstant()), sessionId, accountId).stream().findFirst();
        if (found.isEmpty() && !holdsAccount(shard, accountId)) throw SessionFailures.unavailable();
        return found;
    }

    /** False if the account moved after its shard was read from the directory. The next try finds the new shard. */
    private static boolean holdsAccount(JdbcTemplate shard, UUID accountId) {
        return Boolean.TRUE.equals(shard.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM provider_account WHERE account_id = ?)", Boolean.class, accountId));
    }

    private void saveRevocation(JdbcTemplate shard, UUID sessionId) {
        shard.update("""
                UPDATE app_session SET revoked_at = greatest(issued_at, ?) WHERE session_id = ? AND revoked_at IS NULL
                """, Timestamp.from(clock.instant()), sessionId);
    }

    private static String hash(Refresh token) {
        return RegistrationSecrets.hash(token.tokenId().toString());
    }

    record IssuedTokens(Access access, String accessToken, Refresh refresh, String refreshToken) {}

    private record Placement(String destination, ExternalIdentity identity) {}

    private sealed interface Rotation permits Rotated, Reused, Refused {}

    private record Rotated(IssuedTokens issued) implements Rotation {}

    private record Reused(Instant latestAccessExpiry) implements Rotation {}

    private record Refused() implements Rotation {}

    private record SavedSession(String role, boolean serving, String refreshHash, boolean revoked,
                                Instant latestAccessExpiresAt) {}
}
