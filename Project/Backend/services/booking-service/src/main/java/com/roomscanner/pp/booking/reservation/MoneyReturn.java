package com.roomscanner.pp.booking.reservation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Asks CP to give the customer their money back after a cancellation (PP-09, contract §4.9). CP moves the money. */
@Component
class MoneyReturn {

    record Amount(long amount, String currency) {}

    record Request(String operationId, String idempotencyKey, String orderId, String bookingId, String cpPaymentId,
                   String paymentProvider, String operation, String sourceAccountOwner, String providerId,
                   String originalCaptureReference, Amount amount, String reasonCode) {

        /** All fields: CP refuses a resend with the same key and any other content. */
        String hash() {
            String fields = Stream.of(operationId, idempotencyKey, orderId, bookingId, cpPaymentId, paymentProvider,
                            operation, sourceAccountOwner, providerId, originalCaptureReference, amount.amount(),
                            amount.currency(), reasonCode)
                    .map(field -> Objects.toString(field, "")).collect(Collectors.joining("\0"));
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(fields.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException(unavailable);
            }
        }
    }

    private final EnvelopeCodec codec;

    MoneyReturn(EnvelopeCodec codec) {
        this.codec = codec;
    }

    /**
     * Stores the operation and its message in the caller's transaction on {@code shard}, so CP is asked only if the
     * cancellation commits. The unique idempotency key allows one return per booking. A free booking needs none.
     */
    void request(JdbcTemplate shard, UUID bookingId, String reasonCode) {
        UUID operationId = UUID.randomUUID();
        Request request = shard.queryForObject("""
                SELECT p.*, b.provider_id FROM payment p JOIN booking b USING (booking_id)
                WHERE p.booking_id = ? FOR UPDATE OF p
                """, (row, index) -> request(row, operationId, reasonCode), bookingId);
        if (request.amount().amount() == 0) {
            return;
        }
        shard.update("""
                INSERT INTO payment_operation (operation_id, payment_id, idempotency_key, type, status, amount, currency,
                    reason_code, payload_hash, attempts)
                SELECT ?, payment_id, ?, ?, 'PENDING', ?, ?, ?, ?, 1 FROM payment WHERE booking_id = ?
                """, operationId, request.idempotencyKey(), request.operation(), request.amount().amount(),
                request.amount().currency(), reasonCode, request.hash(), bookingId);
        var pp09 = KafkaOperations.PP_09_PAYMENT_OPERATION;
        // The correlation ID must stay the same on every resend, so it is the operation's own ID.
        new OutboxWriter(shard, codec).enqueue(pp09.requestTopic(), request.operationId(),
                MessageEnvelope.request(pp09.requestType(), request.operationId(), request));
    }

    private static Request request(ResultSet row, UUID operationId, String reasonCode) throws SQLException {
        String operation = operation(row.getString("status"));
        return new Request(operationId.toString(), "pp-booking-" + row.getString("booking_id") + "-return-v1",
                row.getString("order_id"), row.getString("booking_id"), row.getString("cp_payment_id"),
                row.getString("payment_provider"), operation,
                operation.equals("RETURN_PAYOUT") ? "PP_PROVIDER_ACCOUNT" : null, row.getString("provider_id"),
                row.getString("capture_reference"),
                // What the customer really paid: CP compares it with the capture, which is in the gateway's currency.
                new Amount(row.getLong("gateway_amount"), row.getString("gateway_currency")), reasonCode);
    }

    private static String operation(String paymentStatus) {
        return switch (paymentStatus) {
            case "SUCCEEDED" -> "RETURN_PAYOUT"; // pay-now: the provider has the money and sends it back
            case "CAPTURED_HELD" -> "REFUND";    // escrow: CP still holds it
            default -> throw new DataIntegrityViolationException("No money return for a payment in " + paymentStatus);
        };
    }
}
