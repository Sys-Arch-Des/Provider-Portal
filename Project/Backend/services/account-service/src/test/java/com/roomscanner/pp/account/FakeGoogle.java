package com.roomscanner.pp.account;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.LockSupport;
import java.util.function.UnaryOperator;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.springframework.web.util.UriComponentsBuilder;

/**
 * Stands in for Google's token and key endpoints on a local port. Like Google, it accepts each code once and only with
 * the client credentials, callback address and PKCE verifier that belong to it.
 */
final class FakeGoogle implements AutoCloseable {
    static final String CLIENT_ID = "test-client.apps.googleusercontent.com";
    static final String CLIENT_SECRET = "test-client-secret";
    static final String CALLBACK = "http://localhost:5173/api/v1/auth/google/callback";
    static final String ISSUER = "https://accounts.google.com";

    private final HttpServer server;
    private final RSAKey signingKey = rsaKey("google-key");
    private final Map<String, Grant> grants = new HashMap<>();
    private volatile Answer failure;
    private volatile Duration delay = Duration.ZERO;

    FakeGoogle() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/token", this::token);
        server.createContext("/certs", exchange -> respond(exchange, 200, new JWKSet(signingKey.toPublicJWK()).toString()));
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor()); // A slow answer must not hold up the next test.
        server.start();
    }

    String url(String path) {
        return "http://localhost:" + server.getAddress().getPort() + path;
    }

    /** Answers every token request this way until {@link #recover()}. */
    void failWith(int status, String body) {
        failure = new Answer(status, body);
    }

    /** Answers every token request correctly but this late until {@link #recover()}. */
    void answerAfter(Duration delay) {
        this.delay = delay;
    }

    void recover() {
        failure = null;
        delay = Duration.ZERO;
    }

    /** The user approves the request at the authorization address. Returns the code Google adds to the callback. */
    String approve(String authorizationUrl, String subject, String email, Instant now,
                   UnaryOperator<JWTClaimsSet.Builder> changes) {
        return approve(authorizationUrl, changes.apply(new JWTClaimsSet.Builder().issuer(ISSUER).audience(CLIENT_ID)
                .subject(subject).claim("email", email).claim("email_verified", true)
                .claim("nonce", parameter(authorizationUrl, "nonce"))
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(3600)))).build(), signingKey);
    }

    String approve(String authorizationUrl, JWTClaimsSet claims, RSAKey key) {
        String code = UUID.randomUUID().toString();
        synchronized (grants) {
            grants.put(code, new Grant(parameter(authorizationUrl, "code_challenge"), sign(claims, key)));
        }
        return code;
    }

    static RSAKey rsaKey(String id) {
        try {
            return new RSAKeyGenerator(2048).keyID(id).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    static String parameter(String url, String name) {
        String value = UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst(name);
        return value == null ? null : URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private void token(HttpExchange exchange) throws IOException {
        var form = UriComponentsBuilder.newInstance()
                .query(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).build().getQueryParams();
        LockSupport.parkNanos(delay.toNanos());
        Answer failing = failure;
        if (failing != null) {
            respond(exchange, failing.status(), failing.body());
            return;
        }
        if (!CLIENT_ID.equals(decode(form.getFirst("client_id")))
                || !CLIENT_SECRET.equals(decode(form.getFirst("client_secret")))) {
            respond(exchange, 401, "{\"error\":\"invalid_client\"}");
            return;
        }
        Grant grant;
        synchronized (grants) {
            grant = grants.remove(decode(form.getFirst("code")));
        }
        if (grant == null || !"authorization_code".equals(form.getFirst("grant_type"))
                || !CALLBACK.equals(decode(form.getFirst("redirect_uri")))
                || !grant.challenge().equals(challenge(decode(form.getFirst("code_verifier"))))) {
            respond(exchange, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        respond(exchange, 200, "{\"access_token\":\"unused\",\"token_type\":\"Bearer\",\"id_token\":\"" + grant.idToken() + "\"}");
    }

    private static String challenge(String verifier) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(digest.digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String decode(String value) {
        return value == null ? "" : URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String sign(JWTClaimsSet claims, RSAKey key) {
        try {
            var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
            token.sign(new RSASSASigner(key));
            return token.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private record Answer(int status, String body) {}

    private record Grant(String challenge, String idToken) {}
}
