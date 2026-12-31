package com.roomscanner.pp.gateway.ratelimit;

import io.netty.handler.ipfilter.IpFilterRuleType;
import io.netty.handler.ipfilter.IpSubnetFilterRule;
import io.netty.util.NetUtil;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;

/**
 * The address a request came from. It is the other end of the connection, unless that is a trusted proxy. Then it is the
 * last address in {@code X-Forwarded-For}, which the proxy added itself. Everything before that came from the caller, who
 * can write anything there, so it is read only while the address after it is a trusted proxy too.
 */
@Component
class ClientAddress {

    private static final Logger log = LoggerFactory.getLogger(ClientAddress.class);

    private static final String FORWARDED_FOR = "X-Forwarded-For";
    private static final int IPV6_NETWORK_BYTES = 8;

    private final List<IpSubnetFilterRule> trustedProxies;
    private final AtomicBoolean warned = new AtomicBoolean();

    ClientAddress(RateLimitProperties properties) {
        this.trustedProxies = properties.trustedProxies().stream().map(ClientAddress::subnet).toList();
    }

    /** One text for each caller. IPv6 gives a customer a whole /64 network, so that is one caller. */
    String of(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return "unknown"; // the connection has just closed
        }
        InetAddress caller = plain(remote.getAddress().getAddress());
        List<String> forwarded = request.getHeaders().getOrEmpty(FORWARDED_FOR).stream()
                .flatMap(line -> Arrays.stream(line.split(","))).map(String::trim).toList();
        if (!forwarded.isEmpty() && !isTrusted(caller) && warned.compareAndSet(false, true)) {
            log.warn("{} sent X-Forwarded-For but is not in GATEWAY_TRUSTED_PROXIES, so the header is ignored. If it is a "
                    + "proxy, everyone behind it shares one rate limit until it is named there. Logged only once.",
                    caller.getHostAddress());
        }
        for (int i = forwarded.size() - 1; i >= 0 && isTrusted(caller); i--) {
            byte[] address = NetUtil.createByteArrayFromIpAddressString(forwarded.get(i));
            if (address == null) {
                break;
            }
            caller = plain(address);
        }
        return caller instanceof Inet6Address ? network(caller) : caller.getHostAddress();
    }

    private boolean isTrusted(InetAddress address) {
        var socket = new InetSocketAddress(address, 0);
        return trustedProxies.stream().anyMatch(proxy -> proxy.matches(socket));
    }

    private static String network(InetAddress address) {
        byte[] bytes = address.getAddress();
        Arrays.fill(bytes, IPV6_NETWORK_BYTES, bytes.length, (byte) 0);
        return plain(bytes).getHostAddress() + "/64";
    }

    /** Without an IPv6 scope, and an IPv4 address written as IPv6 becomes the IPv4 one. */
    private static InetAddress plain(byte[] address) {
        try {
            return InetAddress.getByAddress(address);
        } catch (UnknownHostException e) {
            throw new IllegalStateException("not an address", e); // only for a wrong number of bytes
        }
    }

    private static IpSubnetFilterRule subnet(String text) {
        try {
            String[] parts = text.trim().split("/", 2);
            byte[] address = NetUtil.createByteArrayFromIpAddressString(parts[0]);
            int prefix = parts.length == 2 ? Integer.parseInt(parts[1]) : address.length * 8;
            return new IpSubnetFilterRule(plain(address), prefix, IpFilterRuleType.ACCEPT);
        } catch (RuntimeException e) {
            throw new IllegalStateException("GATEWAY_TRUSTED_PROXIES must hold IP addresses or subnets such as "
                    + "172.18.0.5 or 10.0.0.0/8, separated by commas, but holds: " + text, e);
        }
    }
}
