package com.roomscanner.pp.booking.order;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;

/**
 * PP-04 payload (contract §4.5). This type refuses only a message PP cannot read: {@code VALIDATION_ERROR} is not a
 * decision, so CP never returns the money for it. A readable value that is wrong, such as another amount or an unknown
 * payment status, must become a stored rejection instead.
 */
record OrderRequest(String orderId, String quoteId, String quoteRequestId, String customerId, String customerName,
                    String customerEmail, String platformId, String providerId, String branchId, String roomId,
                    String membership, LocalDate checkIn, LocalDate checkOut, int quantity, int adults, int children,
                    Money totalAmount, String paymentProvider, String cpPaymentId, String paymentStatus,
                    String captureReference, String merchantReference, Money baseAmount, Money gatewayAmount,
                    String fxQuoteId, BigDecimal fxRate, Instant paidAt, String idempotencyKey) {

    private static final List<String> TEXTS = List.of("orderId", "quoteId", "quoteRequestId", "customerId", "platformId",
            "providerId", "branchId", "roomId", "membership", "checkIn", "checkOut", "paymentProvider", "cpPaymentId",
            "paymentStatus", "captureReference", "merchantReference", "paidAt", "idempotencyKey");
    private static final List<String> OPTIONAL_TEXTS = List.of("customerName", "customerEmail", "fxQuoteId");
    private static final int MAX_NAME = 200;
    private static final int MAX_EMAIL = 320;
    private static final List<String> COUNTS = List.of("quantity", "adults", "children");
    private static final List<String> AMOUNTS = List.of("totalAmount", "baseAmount", "gatewayAmount");

    OrderRequest {
        // The lengths of the columns that store these values.
        requireFits(platformId, 64);
        for (String id : new String[] {orderId, quoteId, quoteRequestId, customerId, cpPaymentId, captureReference}) {
            requireFits(id, 128);
        }
        // Shown to the receptionist only, so odd display data is adjusted: it must never block a paid order.
        customerName = shorten(displayText(customerName), MAX_NAME);
        customerEmail = displayText(customerEmail);
        if (customerEmail != null && customerEmail.length() > MAX_EMAIL) {
            customerEmail = null; // half an address is worse than none
        }
    }

    /** Null when there is nothing to show. PostgreSQL cannot store NUL. */
    private static String displayText(String value) {
        String text = value == null ? "" : value.replace("\0", "").strip();
        return text.isEmpty() ? null : text;
    }

    private static String shorten(String text, int limit) {
        return text == null || text.codePointCount(0, text.length()) <= limit ? text
                : text.substring(0, text.offsetByCodePoints(0, limit));
    }

    /** @throws IllegalArgumentException if a field is missing or has another type; Jackson would coerce it silently */
    static OrderRequest from(EnvelopeCodec codec, JsonNode payload) {
        for (String field : TEXTS) {
            require(isText(payload.path(field)), field);
        }
        for (String field : OPTIONAL_TEXTS) {
            JsonNode value = payload.path(field);
            require(value.isMissingNode() || value.isNull() || value.isTextual(), field);
        }
        for (String field : COUNTS) {
            require(payload.path(field).isIntegralNumber() && payload.path(field).canConvertToInt(), field);
        }
        for (String field : AMOUNTS) {
            JsonNode amount = payload.path(field).path("amount");
            require(amount.isIntegralNumber() && amount.canConvertToLong()
                    && isText(payload.path(field).path("currency")), field);
        }
        try {
            require(payload.path("fxQuoteId").asText().indexOf('\0') < 0, "fxQuoteId");
            return codec.convert(payload, OrderRequest.class);
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            throw new IllegalArgumentException("Invalid PP-04 payload", invalid);
        }
    }

    /** NUL is refused because PostgreSQL cannot store it, and {@link #requestHash} uses it as the separator. */
    private static boolean isText(JsonNode value) {
        return value.isTextual() && !value.textValue().isBlank() && value.textValue().indexOf('\0') < 0;
    }

    private static void require(boolean valid, String field) {
        if (!valid) {
            throw new IllegalArgumentException("Invalid PP-04 field " + field);
        }
    }

    private static void requireFits(String id, int limit) {
        require(id != null && id.codePointCount(0, id.length()) <= limit, "identifier");
    }

    /** CP treats IDs as opaque. Only a canonical UUID can be one of PP's quotes. */
    UUID locatorId() {
        try {
            UUID id = UUID.fromString(quoteId);
            return id.toString().equals(quoteId) ? id : null;
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    /**
     * What a resend may not change (contract §4.2). The display name and email are left out: they decide nothing, and a
     * customer who edits their profile between two attempts must still get the stored decision.
     * The order ID and customer are checked separately. Changing this list makes resends of older orders conflict.
     */
    String requestHash() {
        String fields = Stream.of("ORDER", quoteId, quoteRequestId, providerId, branchId, roomId, membership,
                        checkIn, checkOut, quantity, adults, children, totalAmount.amount(), totalAmount.currency(),
                        paymentProvider, cpPaymentId, paymentStatus, captureReference, merchantReference,
                        baseAmount.amount(), baseAmount.currency(), gatewayAmount.amount(), gatewayAmount.currency(),
                        fxQuoteId, fxRate == null ? null : fxRate.stripTrailingZeros(), paidAt,
                        idempotencyKey)
                .map(field -> Objects.toString(field, "")).collect(Collectors.joining("\0"));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(fields.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
