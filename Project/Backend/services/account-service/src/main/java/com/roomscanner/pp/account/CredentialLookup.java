package com.roomscanner.pp.account;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.roomscanner.pp.account.LoginRouteResolver.Identifier;
import com.roomscanner.pp.account.LoginRouteResolver.IdentifierType;
import com.roomscanner.pp.account.LoginRouteResolver.Route;

import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
final class CredentialLookup {

    private final LoginRouteResolver routes;
    private final Map<String, JdbcTemplate> shards;
    private final PasswordEncoder passwords;
    private final String dummyHash;

    CredentialLookup(LoginRouteResolver routes, AccountShardDataSources accountShards, PasswordEncoder passwords) {
        this.routes = routes;
        this.passwords = passwords;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
        var stores = new HashMap<String, JdbcTemplate>();
        accountShards.byDestination().forEach((destination, source) ->
                stores.put(destination, new JdbcTemplate(source)));
        shards = Map.copyOf(stores);
    }

    Result verify(String identifier, String password) {
        if (identifier == null || password == null || password.length() > AccountPasswords.MAX_LENGTH
                || password.isBlank()) {
            return Rejected.INSTANCE;
        }

        String email = AccountIdentifiers.normalizeEmail(identifier);
        if (AccountIdentifiers.validEmail(email)) {
            return verifyOnSelectedShard(new Identifier(IdentifierType.EMAIL, email), password);
        }
        String phone = AccountIdentifiers.normalizePhone(identifier);
        if (AccountIdentifiers.validPhone(phone)) {
            return verifyOnSelectedShard(new Identifier(IdentifierType.PHONE, phone), password);
        }
        return Rejected.INSTANCE;
    }

    private Result verifyOnSelectedShard(Identifier identifier, String password) {
        Optional<LocalCredential> credential = routes.resolve(identifier)
                .flatMap(route -> findCredentialOnShard(route, identifier)
                        // At most one more shard, and only when the directory names a different route.
                        .or(() -> routes.resolveAfterRejection(identifier, route)
                                .flatMap(current -> findCredentialOnShard(current, identifier))));

        // Compare once for each valid attempt that reaches a credential outcome.
        boolean matches = passwords.matches(password, credential.map(LocalCredential::passwordHash).orElse(dummyHash));
        return credential.<Result>map(candidate -> matches
                        ? new Authenticated(candidate.route(), candidate.role()) : new IncorrectPassword(candidate.route()))
                .orElse(Rejected.INSTANCE);
    }

    private Optional<LocalCredential> findCredentialOnShard(Route route, Identifier identifier) {
        JdbcTemplate shard = shards.get(route.destinationRef());
        if (shard == null) {
            throw new DataRetrievalFailureException("Login destination is not configured");
        }

        return shard.query("""
                SELECT account.role, account.password_hash
                  FROM provider_account account
                  JOIN shard_account_guard guard USING (account_id)
                 WHERE account.account_id = ? AND guard.mode = 'SERVING'
                   AND account.auth_method = 'LOCAL' AND account.account_status = 'ACTIVE'
                   AND CASE ? WHEN 'EMAIL' THEN account.email ELSE account.phone END = ?
                """, (rs, row) -> new LocalCredential(route, rs.getString("role"), rs.getString("password_hash")),
                route.accountId(), identifier.type().name(), identifier.value()).stream().findFirst();
    }

    sealed interface Result permits Authenticated, IncorrectPassword, Rejected {}

    record Authenticated(Route route, String role) implements Result {}

    record IncorrectPassword(Route route) implements Result {}

    enum Rejected implements Result { INSTANCE }

    private record LocalCredential(Route route, String role, String passwordHash) {}
}
