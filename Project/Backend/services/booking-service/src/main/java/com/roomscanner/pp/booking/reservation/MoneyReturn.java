package com.roomscanner.pp.booking.reservation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Asks CP to move a booking's money (PP-09, contract §4.9): back to the customer after a cancellation, or, with escrow, to
 * the provider after the approval.
 */
@Component
class MoneyReturn {

    record Amount(long amount, String currency) {}

    record Request(String operationId, String idempotencyKey, String orderId, String bookingId, String cpPaymentId,
                   String paymentProvider, String operation, String sourceAccountOwner, String providerId,
                   String originalCaptureReference, Amount amount, String reasonCode) {

        /** All fields: CP refuses a resend with the same key and any other content. */
        String hash() {
            return RequestHash.of(operationId, idempotencyKey, orderId, bookingId, cpPaymentId, paymentProvider,
                    operation, sourceAccountOwner, providerId, originalCaptureReference, amount.amount(),
                    amount.currency(), reasonCode);
        }
    }

    private final EnvelopeCodec codec;

    MoneyReturn(EnvelopeCodec codec) {
        this.codec = codec;
    }

    /** Gives the customer their money back after a cancellation. */
    void request(JdbcTemplate shard, UUID bookingId, String reasonCode) {
        String paymentStatus = shard.queryForObject("SELECT status FROM payment WHERE booking_id = ? FOR UPDATE",
                String.class, bookingId);
        ask(shard, bookingId, operation(paymentStatus), reasonCode);
    }

    /**
     * Gives the provider the escrow money of a booking they approved. The payment stays {@code CAPTURED_HELD}, so a later
     * cancellation is still a refund (contract §4.11).
     */
    void release(JdbcTemplate shard, UUID bookingId) {
        ask(shard, bookingId, "RELEASE", "PROVIDER_APPROVED");
    }

    /**
     * Stores the operation and its message in the caller's transaction on {@code shard}, so CP is asked only if the change
     * of the booking commits. The unique idempotency key allows one return and one release per booking. A free booking
     * needs none.
     */
    private void ask(JdbcTemplate shard, UUID bookingId, String operation, String reasonCode) {
        UUID operationId = UUID.randomUUID();
        Request request = shard.queryForObject("""
                SELECT p.*, b.provider_id FROM payment p JOIN booking b USING (booking_id)
                WHERE p.booking_id = ? FOR UPDATE OF p
                """, (row, index) -> request(row, operationId, operation, reasonCode), bookingId);
        if (request == null) {
            return;
        }
        shard.update("""
                INSERT INTO payment_operation (operation_id, payment_id, idempotency_key, type, status, amount, currency,
                    reason_code, payload_hash, attempts)
                SELECT ?, payment_id, ?, ?, 'PENDING', ?, ?, ?, ?, 1 FROM payment WHERE booking_id = ?
                """, operationId, request.idempotencyKey(), request.operation(), request.amount().amount(),
                request.amount().currency(), reasonCode, request.hash(), bookingId);
        if (request.operation().equals("REFUND")) { // contract §4.11; a pay-now payment stays SUCCEEDED
            shard.update("UPDATE payment SET status = 'REFUND_PENDING', updated_at = now() WHERE booking_id = ?", bookingId);
        }
        send(shard, request, 1);
    }

    /**
     * Asks CP again about an operation that has no final result, in the caller's transaction. CP does the operation once and
     * answers with what it knows. Nothing happens if the operation has a result by now, or if another instance sends it.
     *
     * @param attempts how often it was sent when the caller found it
     */
    void resend(JdbcTemplate shard, UUID operationId, int attempts) {
        shard.query("""
                SELECT p.*, b.provider_id, o.type, o.reason_code, o.payload_hash
                FROM payment_operation o JOIN payment p USING (payment_id) JOIN booking b USING (booking_id)
                WHERE o.operation_id = ? AND o.attempts = ? AND o.status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')
                FOR UPDATE OF o SKIP LOCKED
                """, row -> {
            Request request = request(row, operationId, row.getString("type"), row.getString("reason_code"));
            if (request == null || !request.hash().equals(row.getString("payload_hash"))) {
                throw new IllegalStateException("The payment changed after the first request, so CP would refuse this one");
            }
            shard.update("UPDATE payment_operation SET attempts = ?, updated_at = now() WHERE operation_id = ?",
                    attempts + 1, operationId);
            send(shard, request, attempts + 1);
        }, operationId, attempts);
    }

    private void send(JdbcTemplate shard, Request request, int attempt) {
        var pp09 = KafkaOperations.PP_09_PAYMENT_OPERATION;
        // The correlation ID must stay the same on every resend, so it is the operation's own ID.
        new OutboxWriter(shard, codec).enqueue(pp09.requestTopic(), request.operationId(),
                new MessageEnvelope<>(UUID.randomUUID().toString(), request.operationId(), pp09.requestType(),
                        Instant.now(), attempt, request));
    }

    /** Null when the booking was free. */
    private static Request request(ResultSet row, UUID operationId, String operation, String reasonCode)
            throws SQLException {
        if (row.getLong("gateway_amount") == 0) {
            if (row.getLong("base_amount") == 0) {
                return null;
            }
            throw new DataIntegrityViolationException("A booking with a price has no paid amount");
        }
        String key = "pp-booking-" + row.getString("booking_id") + (operation.equals("RELEASE") ? "-release-v1" : "-return-v1");
        return new Request(operationId.toString(), key,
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
