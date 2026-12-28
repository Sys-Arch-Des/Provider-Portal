package com.roomscanner.pp.account;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.http.HttpClient;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Google's OpenID Connect server flow. Only an ID token that Google signed for this client and this attempt gives an
 * identity. See https://developers.google.com/identity/openid-connect/openid-connect#server-flow
 */
@Component
@EnableConfigurationProperties(GoogleProperties.class)
final class GoogleClient {
    /** Google documents both spellings of its issuer. Accounts always store this one. */
    static final String ISSUER = "https://accounts.google.com";
    private static final Set<String> ISSUERS = Set.of(ISSUER, "accounts.google.com");

    private static final Logger log = LoggerFactory.getLogger(GoogleClient.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_KEYS_BYTES = 50 * 1024;

    private final GoogleProperties settings;
    private final RestClient http;
    private final DefaultJWTProcessor<SecurityContext> idTokens = new DefaultJWTProcessor<>();

    GoogleClient(GoogleProperties settings, Clock clock) throws MalformedURLException {
        this.settings = settings;
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        requests.setReadTimeout(READ_TIMEOUT);
        http = RestClient.builder().requestFactory(requests).build();

        // Keeps Google's keys between sign-ins and reads them again when a token names a new one.
        var keys = JWKSourceBuilder.create(URI.create(settings.keysUrl()).toURL(), new DefaultResourceRetriever(
                (int) CONNECT_TIMEOUT.toMillis(), (int) READ_TIMEOUT.toMillis(), MAX_KEYS_BYTES)).build();
        idTokens.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
        idTokens.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(settings.clientId(), null,
                Set.of("iss", "sub", "exp", "nonce")) {
            @Override
            protected Date currentTime() {
                return Date.from(clock.instant());
            }
        });
    }

    void requireConfigured() {
        if (!settings.configured()) throw GoogleFailures.unavailable();
    }

    String authorizationUrl(String state, String nonce, String codeChallenge) {
        return UriComponentsBuilder.fromUriString(settings.authorizationUrl())
                .queryParam("client_id", "{client}").queryParam("redirect_uri", "{callback}")
                .queryParam("response_type", "code").queryParam("scope", "{scope}")
                .queryParam("state", state).queryParam("nonce", nonce)
                .queryParam("code_challenge", codeChallenge).queryParam("code_challenge_method", "S256")
                // Lets someone with several Google accounts pick one instead of silently reusing the last.
                .queryParam("prompt", "select_account")
                .encode().buildAndExpand(settings.clientId(), settings.callbackUrl(), "openid email").toUriString();
    }

    GoogleUser identify(String code, String codeVerifier, String nonce) {
        return verify(redeem(code, codeVerifier), nonce);
    }

    private String redeem(String code, String codeVerifier) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("code_verifier", codeVerifier);
        form.add("client_id", settings.clientId());
        form.add("client_secret", settings.clientSecret());
        form.add("redirect_uri", settings.callbackUrl());
        try {
            TokenAnswer answer = http.post().uri(URI.create(settings.tokenUrl()))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(TokenAnswer.class);
            if (answer != null && answer.idToken() != null) return answer.idToken();
            log.warn("Google's token response has no ID token");
            throw GoogleFailures.unavailable();
        } catch (HttpClientErrorException e) {
            String error = errorName(e);
            // The code was already used, has expired or belongs to another attempt.
            if ("invalid_grant".equals(error)) throw GoogleFailures.expired();
            // Anything else, such as invalid_client or redirect_uri_mismatch, means our settings are wrong.
            log.error("Google refused the token request: {} {}", e.getStatusCode().value(), error);
            throw GoogleFailures.unavailable();
        } catch (RestClientException e) {
            // The message can hold Google's response, so log only the kind of failure.
            log.warn("Google's token endpoint failed: {}", e.getClass().getSimpleName());
            throw GoogleFailures.unavailable();
        }
    }

    private static String errorName(HttpClientErrorException response) {
        try {
            TokenAnswer answer = response.getResponseBodyAs(TokenAnswer.class);
            return answer == null ? null : answer.error();
        } catch (RestClientException e) {
            return null;
        }
    }

    private GoogleUser verify(String idToken, String nonce) {
        JWTClaimsSet claims;
        try {
            claims = idTokens.process(idToken, null);
            if (ISSUERS.contains(claims.getIssuer()) && nonce.equals(claims.getStringClaim("nonce"))
                    && !claims.getSubject().isBlank()) {
                return new GoogleUser(new ExternalIdentity(ISSUER, claims.getSubject()), verifiedEmail(claims));
            }
            log.warn("Google ID token refused: issuer, nonce or subject does not match");
        } catch (ParseException | BadJOSEException e) {
            log.warn("Google ID token refused: {}", e.getMessage());
        } catch (JOSEException e) {
            log.warn("Google's signing keys could not be read: {}", e.getClass().getSimpleName());
            throw GoogleFailures.unavailable();
        }
        throw GoogleFailures.failed();
    }

    private static String verifiedEmail(JWTClaimsSet claims) throws ParseException {
        String email = claims.getStringClaim("email");
        if (email == null || !Boolean.TRUE.equals(claims.getBooleanClaim("email_verified"))) return null;
        String normalized = AccountIdentifiers.normalizeEmail(email);
        return normalized.isEmpty() || normalized.length() > AccountIdentifiers.MAX_EMAIL_LENGTH ? null : normalized;
    }

    /** The email is null unless Google has verified it. It is only for a new account, never for finding one. */
    record GoogleUser(ExternalIdentity identity, String email) {}

    private record TokenAnswer(@JsonProperty("id_token") String idToken, String error) {}
}
