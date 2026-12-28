package com.roomscanner.pp.gateway.security;

import com.roomscanner.pp.gateway.GatewayProperties;
import com.roomscanner.pp.gateway.login.AccountServiceCopies;
import io.netty.channel.ChannelOption;
import java.time.Duration;
import java.util.Iterator;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

/**
 * Asks Account Service whether an access token is usable. It decrypts the token and checks its expiry, the revocation
 * store and the saved session, so the gateway needs neither the token key nor the revocation Redis. The key would also
 * let its holder create tokens.
 *
 * <p>A check that gets no answer from one copy goes on to the next. That is safe even when the first copy received it,
 * because a check changes nothing.
 */
@Component
class SessionClient {

    private static final Logger log = LoggerFactory.getLogger(SessionClient.class);

    private final WebClient http;
    private final AccountServiceCopies copies;
    private final Duration timeout;

    SessionClient(WebClient.Builder http, AccountServiceCopies copies, GatewayProperties properties) {
        this.copies = copies;
        this.timeout = properties.sessionCheckTimeout();
        // A killed container swallows connections. Giving up half-way leaves time to ask another copy.
        this.http = http.clientConnector(new ReactorClientHttpConnector(HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) timeout.dividedBy(2).toMillis()))).build();
    }

    /** @param authorization the whole {@code Authorization} header, passed on as it came */
    Mono<Check> check(String authorization) {
        return copies.openCircuitsLast()
                .flatMap(all -> askNext(all.iterator(), authorization))
                .timeout(timeout)
                .onErrorResume(error -> {
                    log.warn("Could not check a session with Account Service: {}", error.toString());
                    return Mono.just(new Unavailable());
                });
    }

    private Mono<Check> askNext(Iterator<ServiceInstance> copies, String authorization) {
        if (!copies.hasNext()) {
            return Mono.error(() -> new IllegalStateException("no copy could be reached"));
        }
        ServiceInstance copy = copies.next();
        return http.get().uri(copy.getUri() + "/api/v1/auth/session")
                .headers(headers -> headers.set("Authorization", authorization))
                .exchangeToMono(SessionClient::read)
                .onErrorResume(WebClientRequestException.class, error -> {
                    log.warn("Account Service at {}:{} did not check a session: {}", copy.getHost(), copy.getPort(),
                            error.toString());
                    return askNext(copies, authorization);
                });
    }

    /** Only a 200 that names an account lets a request through, and only a 401 says that the token is bad. */
    private static Mono<Check> read(ClientResponse response) {
        if (response.statusCode().isSameCodeAs(HttpStatus.UNAUTHORIZED)) {
            return response.releaseBody().thenReturn(new Refused());
        }
        if (!response.statusCode().isSameCodeAs(HttpStatus.OK)) {
            return response.createError();
        }
        return response.bodyToMono(Session.class)
                .filter(session -> session.accountId() != null)
                .<Check>map(session -> new Verified(session.accountId()))
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("the session names no account")));
    }

    sealed interface Check permits Verified, Refused, Unavailable {
    }

    /** The provider ID is the account ID (ERD: {@code provider_id = account_id}). */
    record Verified(UUID providerId) implements Check {
    }

    record Refused() implements Check {
    }

    record Unavailable() implements Check {
    }

    private record Session(UUID accountId) {
    }
}
