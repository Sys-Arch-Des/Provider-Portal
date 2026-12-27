package com.roomscanner.pp.booking.reservation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** SHA-256 over the fields that a resend may not change. */
final class RequestHash {

    private RequestHash() {}

    static String of(Object... fields) {
        String joined = Stream.of(fields).map(field -> Objects.toString(field, "")).collect(Collectors.joining("\0"));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(joined.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
