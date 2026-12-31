package com.roomscanner.pp.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

/** The proxies here are 10.0.0.0/24, 172.18.0.5 and 2001:db8:ffff::/48. */
@ExtendWith(OutputCaptureExtension.class)
class ClientAddressTest {

    private final ClientAddress addresses = trusting("10.0.0.0/24", " 172.18.0.5 ", "2001:db8:ffff::/48");

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // connected directly: the header is the caller's own
            "203.0.113.7|198.51.100.1|203.0.113.7", "10.0.1.1|198.51.100.1|10.0.1.1", "172.18.0.6|198.51.100.1|172.18.0.6",
            // through one proxy: only the address that the proxy added at the end counts
            "10.0.0.2|203.0.113.7|203.0.113.7", "172.18.0.5|203.0.113.7|203.0.113.7",
            "10.0.0.2|198.51.100.1, 203.0.113.7|203.0.113.7", "2001:db8:ffff::1|203.0.113.7|203.0.113.7",
            // the caller claims to be behind a proxy
            "10.0.0.2|198.51.100.1, 10.0.0.9, 203.0.113.7|203.0.113.7",
            // through two proxies
            "10.0.0.2|198.51.100.1, 203.0.113.7, 172.18.0.5|203.0.113.7",
            // nothing usable in the header, so all that is known is the proxy
            "10.0.0.2|unknown|10.0.0.2", "10.0.0.2|203.0.113.7:4711|10.0.0.2", "10.0.0.2|example.test|10.0.0.2",
            "10.0.0.2|' '|10.0.0.2"})
    void theAddressIsTheLastOneThatNoTrustedProxyHas(String connection, String forwardedFor, String expected)
            throws Exception {
        assertThat(address(addresses, connection, forwardedFor)).isEqualTo(expected);
    }

    @Test
    void aProxyThatSendsNoHeaderIsTheCallerItself() throws Exception {
        assertThat(address(addresses, "10.0.0.2")).isEqualTo("10.0.0.2");
    }

    @Test
    void aHeaderSentTwiceIsReadAsOneList() throws Exception {
        assertThat(address(addresses, "10.0.0.2", "198.51.100.1", "203.0.113.7")).isEqualTo("203.0.113.7");
    }

    @Test
    void noProxyIsTrustedByDefault() throws Exception {
        assertThat(address(trusting(), "127.0.0.1", "203.0.113.7")).isEqualTo("127.0.0.1");
    }

    /** One customer has a whole /64, so changing the last part must not start a new count. */
    @Test
    void anIpv6NetworkIsOneCaller() throws Exception {
        String first = address(addresses, "2001:db8:1:2::1");

        assertThat(address(addresses, "2001:db8:1:2:ffff:1:2:3")).isEqualTo(first);
        assertThat(address(addresses, "2001:db8:1:3::1")).isNotEqualTo(first);
        assertThat(address(addresses, "10.0.0.2", "2001:db8:1:2::9")).isEqualTo(first);
    }

    @Test
    void anIpv4AddressWrittenAsIpv6IsTheSameCaller() throws Exception {
        assertThat(address(addresses, "10.0.0.2", "::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
    }

    @Test
    void aConnectionThatHasJustClosedHasNoAddress() {
        assertThat(addresses.of(MockServerHttpRequest.get("/").build())).isEqualTo("unknown");
    }

    /** Otherwise nobody would see why all users of the web app share one limit. */
    @Test
    void aForwardedAddressFromAnUnknownMachineIsWarnedAboutOnce(CapturedOutput log) throws Exception {
        address(addresses, "10.0.0.2", "203.0.113.7");
        address(addresses, "172.18.0.9");
        assertThat(log).doesNotContain("GATEWAY_TRUSTED_PROXIES");

        address(addresses, "172.18.0.9", "203.0.113.7");
        address(addresses, "172.18.0.10", "203.0.113.7");

        assertThat(log.toString().lines().filter(line -> line.contains("GATEWAY_TRUSTED_PROXIES"))).singleElement()
                .asString().contains("WARN", "172.18.0.9").doesNotContain("203.0.113.7");
    }

    /** A name would be looked up only once, at the start, so it is refused like a typing mistake. */
    @ParameterizedTest
    @ValueSource(strings = {"web", "10.0.0.0/33", "10.0.0.0/", "10.0.0", "localhost/32"})
    void aMistypedProxyStopsTheStart(String proxy) {
        assertThatThrownBy(() -> trusting(proxy)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("GATEWAY_TRUSTED_PROXIES").hasMessageContaining(proxy);
    }

    private static ClientAddress trusting(String... proxies) {
        return new ClientAddress(new RateLimitProperties(Duration.ofMinutes(1), 1, 1, 1, List.of(proxies), null));
    }

    private static String address(ClientAddress addresses, String connection, String... forwardedFor) throws Exception {
        var request = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(InetAddress.getByName(connection), 50000));
        for (String line : forwardedFor) request.header("X-Forwarded-For", line);
        return addresses.of(request.build());
    }
}
