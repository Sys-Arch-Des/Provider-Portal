package com.roomscanner.pp.account;

import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Encrypts and reads the access and refresh JWEs. Direct AES-256-GCM also authenticates the token, so only a holder of
 * the key can create one. The keys differ, so a service that receives the access key cannot create refresh tokens.
 */
@Component
final class SessionTokens {
    private static final int KEY_BYTES = 32;
    private static final String ISSUER = "pp-account-service";
    private static final String SESSION = "sid";
    private static final String ROLE = "role";
    private static final String ACCESS_TOKEN = "access_jti";
    // Named apart from iss and sub, which are RoomScanner and the account ID.
    private static final String PROVIDER_ISSUER = "idp_iss";
    private static final String PROVIDER_SUBJECT = "idp_sub";

    private final byte[] accessKey;
    private final byte[] refreshKey;
    private final Clock clock;

    SessionTokens(@Value("${account.session.access-key}") String accessKey,
                  @Value("${account.session.refresh-key}") String refreshKey, Clock clock) {
        this.accessKey = key(accessKey, "Access");
        this.refreshKey = key(refreshKey, "Refresh");
        this.clock = clock;
        if (this.accessKey != null && Arrays.equals(this.accessKey, this.refreshKey)) {
            throw new IllegalArgumentException("Access and refresh token keys must differ");
        }
    }

    void requireConfigured() {
        if (accessKey == null || refreshKey == null) throw SessionFailures.unavailable();
    }

    String encrypt(Access token) {
        var claims = claims(token.tokenId(), token.sessionId(), token.accountId(), token.expiresAt())
                .claim(ROLE, token.role());
        if (token.identity() != null) {
            claims.claim(PROVIDER_ISSUER, token.identity().issuer()).claim(PROVIDER_SUBJECT, token.identity().subject());
        }
        return encrypt(accessKey, claims.build());
    }

    String encrypt(Refresh token) {
        return encrypt(refreshKey, claims(token.tokenId(), token.sessionId(), token.accountId(), token.expiresAt())
                .claim(ACCESS_TOKEN, token.accessTokenId().toString()).build());
    }

    Optional<Access> readAccess(String token) {
        return read(accessKey, token, claims -> new Access(uuid(claims.getJWTID()), uuid(claims.getStringClaim(SESSION)),
                uuid(claims.getSubject()), claims.getStringClaim(ROLE), identity(claims),
                claims.getExpirationTime().toInstant()));
    }

    Optional<Refresh> readRefresh(String token) {
        return read(refreshKey, token, claims -> new Refresh(uuid(claims.getJWTID()), uuid(claims.getStringClaim(SESSION)),
                uuid(claims.getSubject()), uuid(claims.getStringClaim(ACCESS_TOKEN)),
                claims.getExpirationTime().toInstant()));
    }

    private JWTClaimsSet.Builder claims(UUID tokenId, UUID sessionId, UUID accountId, Instant expiresAt) {
        return new JWTClaimsSet.Builder().issuer(ISSUER).subject(accountId.toString()).jwtID(tokenId.toString())
                .issueTime(Date.from(clock.instant())).expirationTime(Date.from(expiresAt))
                .claim(SESSION, sessionId.toString());
    }

    private String encrypt(byte[] key, JWTClaimsSet claims) {
        requireConfigured();
        try {
            var token = new EncryptedJWT(new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
                    .type(JOSEObjectType.JWT).build(), claims);
            token.encrypt(new DirectEncrypter(key));
            return token.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot encrypt session token", e);
        }
    }

    private <T> Optional<T> read(byte[] key, String text, ClaimReader<T> reader) {
        requireConfigured();
        try {
            EncryptedJWT token = parse(text);
            if (!JWEAlgorithm.DIR.equals(token.getHeader().getAlgorithm())
                    || !EncryptionMethod.A256GCM.equals(token.getHeader().getEncryptionMethod())) {
                return Optional.empty();
            }
            token.decrypt(new DirectDecrypter(key));
            JWTClaimsSet claims = token.getJWTClaimsSet();
            if (!clock.instant().isBefore(claims.getExpirationTime().toInstant())) return Optional.empty();
            return Optional.of(reader.read(claims));
        } catch (ParseException | JOSEException e) {
            return Optional.empty();
        }
    }

    private static EncryptedJWT parse(String text) throws ParseException {
        try {
            return EncryptedJWT.parse(text);
        } catch (IllegalArgumentException | NullPointerException e) {
            // The library throws these instead of ParseException for some headers, such as one without "enc".
            throw new ParseException("Unreadable token header", 0);
        }
    }

    private static ExternalIdentity identity(JWTClaimsSet claims) throws ParseException {
        String issuer = claims.getStringClaim(PROVIDER_ISSUER);
        return issuer == null ? null : new ExternalIdentity(issuer, claims.getStringClaim(PROVIDER_SUBJECT));
    }

    private static UUID uuid(String value) {
        return UUID.fromString(value);
    }

    private static byte[] key(String encoded, String name) {
        if (encoded.isBlank()) return null;
        byte[] key;
        try {
            key = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(name + " token key must be Base64");
        }
        if (key.length != KEY_BYTES) {
            throw new IllegalArgumentException(name + " token key must encode " + KEY_BYTES + " bytes");
        }
        return key;
    }

    @FunctionalInterface
    private interface ClaimReader<T> {
        T read(JWTClaimsSet claims) throws ParseException;
    }

    /** The identity is the one an external provider confirmed, or null for an account with a password. */
    record Access(UUID tokenId, UUID sessionId, UUID accountId, String role, ExternalIdentity identity,
                  Instant expiresAt) {}

    /** Names the access token issued with it, so a refresh can revoke that token. */
    record Refresh(UUID tokenId, UUID sessionId, UUID accountId, UUID accessTokenId, Instant expiresAt) {}
}
