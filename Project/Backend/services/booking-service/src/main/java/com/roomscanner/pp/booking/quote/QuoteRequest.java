package com.roomscanner.pp.booking.quote;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;

/** PP-08 payload. Pass the verified platform and customer identity, never transport retry metadata. */
public record QuoteRequest(String quoteRequestId, String customerId, String platformId, String roomId,
                           LocalDate checkIn, LocalDate checkOut, int quantity, int adults, int children) {

    /** Longest stay PP quotes (PP contract D25). A hold locks one inventory row per night in one transaction. */
    static final int MAX_NIGHTS = 30;

    public QuoteRequest {
        if (invalidId(quoteRequestId, 128) || invalidId(customerId, 128) || invalidId(platformId, 64)
                || roomId == null || roomId.isBlank() || checkIn == null || checkOut == null
                || !checkOut.isAfter(checkIn) || ChronoUnit.DAYS.between(checkIn, checkOut) > MAX_NIGHTS
                || quantity < 1 || adults < 1 || children < 0) {
            throw new IllegalArgumentException("Invalid PP-08 identity or stay");
        }
    }

    private static boolean invalidId(String id, int limit) {
        return id == null || id.isBlank() || id.indexOf('\0') >= 0 || id.codePointCount(0, id.length()) > limit;
    }

    /** CP treats IDs as opaque. Only canonical PP room IDs can match our UUID locator. */
    UUID locatorId() {
        try {
            UUID id = UUID.fromString(roomId);
            return id.toString().equals(roomId) ? id : null;
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    /** Same fixed stay fields as CP QuoteService.Stay. The key and customer are checked separately. */
    String stayHash() {
        String stay = "QUOTE\nroomId=" + roomId + "\ncheckIn=" + checkIn + "\ncheckOut=" + checkOut
                + "\nquantity=" + quantity + "\nadults=" + adults + "\nchildren=" + children;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(stay.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
