package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import com.nimbusds.jwt.JWTClaimsSet;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Google's two endpoints fail one at a time here. Every client is new, so no signing key is in its cache. */
// A call without a time limit never returns, so it runs in a thread that JUnit can stop waiting for.
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class GoogleClientTest {
    private static final FakeGoogle GOOGLE = new FakeGoogle();
    private static final String VERIFIER = "a-code-verifier-that-only-this-browser-has";
    private static final String NONCE = "nonce";
    /** Two connections and two reads within their limits, plus room for a busy machine. */
    private static final Duration LIMIT = Duration.ofSeconds(20);

    enum Outage {
        REFUSES(null),
        NEVER_ANSWERS(""),
        STOPS_HALFWAY("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1000\r\n\r\n{"),
        FAILS("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"),
        SENDS_NO_JSON("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 4\r\nConnection: close\r\n\r\noops");

        private final String answer;

        Outage(String answer) {
            this.answer = answer;
        }
    }

    @AfterAll
    static void stopGoogle() {
        GOOGLE.close();
    }

    @ParameterizedTest
    @EnumSource(Outage.class)
    void brokenTokenEndpointIsReportedInTime(Outage outage) throws Exception {
        try (var broken = new BrokenServer(outage)) {
            assertUnavailableInTime(client(broken.url(), GOOGLE.url("/certs")));
        }
    }

    @ParameterizedTest
    @EnumSource(Outage.class)
    void brokenKeysEndpointIsReportedInTime(Outage outage) throws Exception {
        try (var broken = new BrokenServer(outage)) {
            assertUnavailableInTime(client(GOOGLE.url("/token"), broken.url()));
        }
    }

    @Test
    void emailThatIsTooLongIsNotUsed() throws Exception {
        var client = client(GOOGLE.url("/token"), GOOGLE.url("/certs"));
        String domain = "@example.test";
        String longest = "a".repeat(AccountIdentifiers.MAX_EMAIL_LENGTH - domain.length()) + domain;
        assertThat(client.identify(approve(client, longest), VERIFIER, NONCE).email()).isEqualTo(longest);
        assertThat(client.identify(approve(client, "a" + longest), VERIFIER, NONCE).email()).isNull();
        assertThat(client.identify(approve(client, " "), VERIFIER, NONCE).email()).isNull();
    }

    private static void assertUnavailableInTime(GoogleClient client) throws Exception {
        String code = approve(client, "guest@example.test");
        long started = System.nanoTime();
        var failure = catchThrowableOfType(RegistrationFailure.class, () -> client.identify(code, VERIFIER, NONCE));
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(LIMIT);
        assertThat(failure.code).isEqualTo("GOOGLE_SIGN_IN_UNAVAILABLE");
    }

    private static String approve(GoogleClient client, String email) throws Exception {
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
        return GOOGLE.approve(client.authorizationUrl("state", NONCE, challenge), "google-user", email,
                Clock.systemUTC().instant(), (JWTClaimsSet.Builder claims) -> claims);
    }

    private static GoogleClient client(String tokenUrl, String keysUrl) throws IOException {
        return new GoogleClient(new GoogleProperties(FakeGoogle.CLIENT_ID, FakeGoogle.CLIENT_SECRET, FakeGoogle.CALLBACK,
                "https://accounts.google.com/o/oauth2/v2/auth", tokenUrl, keysUrl), Clock.systemUTC());
    }

    /** Sends the same fixed bytes to every connection and then keeps it open, so only a time limit can end the call. */
    private static final class BrokenServer implements AutoCloseable {
        private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final List<Socket> connections = new ArrayList<>();

        BrokenServer(Outage outage) throws IOException {
            if (outage == Outage.REFUSES) {
                server.close();
                return;
            }
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        Socket connection = server.accept();
                        synchronized (connections) {
                            connections.add(connection);
                        }
                        connection.getOutputStream().write(outage.answer.getBytes(StandardCharsets.US_ASCII));
                    }
                } catch (IOException e) {
                    // The test closed the server.
                }
            });
        }

        String url() {
            return "http://" + server.getInetAddress().getHostAddress() + ":" + server.getLocalPort() + "/";
        }

        @Override
        public void close() throws IOException {
            server.close();
            synchronized (connections) {
                for (Socket connection : connections) connection.close();
            }
        }
    }
}
