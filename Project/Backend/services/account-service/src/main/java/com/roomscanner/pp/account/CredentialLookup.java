package com.roomscanner.pp.account;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.sql.DataSource;

import com.roomscanner.pp.account.LoginRouteResolver.Identifier;
import com.roomscanner.pp.account.LoginRouteResolver.IdentifierType;
import com.roomscanner.pp.account.LoginRouteResolver.Route;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
final class CredentialLookup {

    private static final Pattern EMAIL = Pattern.compile("[a-z0-9_-]+@[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+");
    private static final Pattern PHONE = Pattern.compile("\\+[1-9][0-9]{1,14}");

    private final LoginRouteResolver routes;
    private final Map<String, JdbcTemplate> shards;
    private final Pbkdf2PasswordEncoder passwords = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();

    CredentialLookup(LoginRouteResolver routes,
                     @Qualifier("shard1DataSource") DataSource shard1,
                     @Qualifier("shard2DataSource") DataSource shard2) {
        this.routes = routes;
        shards = Map.of("shard-1", new JdbcTemplate(shard1), "shard-2", new JdbcTemplate(shard2));
    }

    Result verify(String identifier, String password) {
        if (identifier == null || password == null || password.length() > 256 || password.isBlank()) {
            return Rejected.INSTANCE;
        }

        String value = identifier.strip().toLowerCase(Locale.ROOT);
        if (value.length() <= 254 && EMAIL.matcher(value).matches()) {
            return verifyOnSelectedShard(new Identifier(IdentifierType.EMAIL, value), password);
        }
        if (PHONE.matcher(value).matches()) {
            return verifyOnSelectedShard(new Identifier(IdentifierType.PHONE, value), password);
        }
        return Rejected.INSTANCE;
    }

    private Result verifyOnSelectedShard(Identifier identifier, String password) {
        var resolved = routes.resolve(identifier);
        if (resolved.isEmpty()) {
            return Rejected.INSTANCE;
        }

        Route route = resolved.get();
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
                """, (rs, row) -> new LocalCredential(rs.getString("role"), rs.getString("password_hash")),
                route.accountId(), identifier.type().name(), identifier.value()).stream().findFirst()
                .<Result>map(credential -> passwords.matches(password, credential.passwordHash())
                        ? new Authenticated(route, credential.role()) : new IncorrectPassword(route))
                .orElse(Rejected.INSTANCE);
    }

    sealed interface Result permits Authenticated, IncorrectPassword, Rejected {}

    record Authenticated(Route route, String role) implements Result {}

    record IncorrectPassword(Route route) implements Result {}

    enum Rejected implements Result { INSTANCE }

    private record LocalCredential(String role, String passwordHash) {}
}
