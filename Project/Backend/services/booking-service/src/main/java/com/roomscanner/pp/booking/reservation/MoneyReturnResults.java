package com.roomscanner.pp.booking.reservation;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stores what became of a money return or an escrow release (CP-05, contract §4.9). The booking stays cancelled or
 * approved, whatever the result is.
 */
@Component
class MoneyReturnResults {

    private static final Logger log = LoggerFactory.getLogger(MoneyReturnResults.class);
    private static final Set<String> FINAL = Set.of("SUCCEEDED", "FAILED", "UNSUPPORTED");

    /**
     * @param providerOperationReference PayPal's ID of the return or release, null if CP never asked PayPal
     * @param failureCode                null if it succeeded
     */
    record Result(UUID operationId, String idempotencyKey, String status, String providerOperationReference,
                  String failureCode) {}

    private record Operation(String type, String idempotencyKey, String status) {}

    private final BookingDatabases databases;
    private final BookingOutcomes outcomes;

    MoneyReturnResults(BookingDatabases databases, BookingOutcomes outcomes) {
        this.databases = databases;
        this.outcomes = outcomes;
    }

    /**
     * Safe to repeat: only the first final result changes something. A database error is thrown, so the caller can try
     * the same result again.
     */
    void apply(Result result) {
        if (!FINAL.contains(result.status())) {
            return; // CP is still working on it: the operation stays pending
        }
        // A result does not always name the booking, so the operation is looked up on every shard.
        for (ShardId id : databases.shardIds()) {
            JdbcTemplate shard = databases.shard(id);
            var booking = shard.queryForList("""
                    SELECT p.booking_id FROM payment_operation o JOIN payment p USING (payment_id) WHERE o.operation_id = ?
                    """, UUID.class, result.operationId());
            if (!booking.isEmpty()) {
                new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())))
                        .executeWithoutResult(status -> store(id, shard, booking.getFirst(), result));
                return;
            }
        }
        log.warn("CP sent a result for operation {}, which we never asked for", result.operationId());
    }

    private void store(ShardId id, JdbcTemplate shard, UUID booking, Result result) {
        // The booking first, as in a cancellation. Two copies of one result wait for each other here.
        String bookingStatus = shard.queryForObject("SELECT status FROM booking WHERE booking_id = ? FOR UPDATE",
                String.class, booking);
        Operation operation = shard.queryForObject(
                "SELECT type, idempotency_key, status FROM payment_operation WHERE operation_id = ? FOR UPDATE",
                (row, index) -> new Operation(row.getString("type"), row.getString("idempotency_key"),
                        row.getString("status")), result.operationId());
        if (!operation.idempotencyKey().equals(result.idempotencyKey())) {
            log.error("The result for operation {} has another idempotency key and was not used", result.operationId());
            return;
        }
        if (FINAL.contains(operation.status())) {
            if (!operation.status().equals(result.status())) {
                log.error("Operation {} is already {}; CP now says {}", result.operationId(), operation.status(),
                        result.status());
            }
            return;
        }
        shard.update("""
                UPDATE payment_operation SET status = ?, gateway_reference = ?, failure_code = ?, version = version + 1,
                    updated_at = now()
                WHERE operation_id = ?
                """, result.status(), result.providerOperationReference(), result.failureCode(), result.operationId());
        if (!result.status().equals("SUCCEEDED")) {
            // Nothing asks again after a final answer. Only a release that a refund replaced needs no action.
            log.atLevel("RELEASE_SUPERSEDED_BY_REFUND".equals(result.failureCode()) ? Level.INFO : Level.ERROR)
                    .log("{} {} of booking {} ended as {} ({}): the money was not moved", operation.type(),
                            result.operationId(), booking, result.status(), result.failureCode());
        }
        updatePayment(shard, booking, operation.type(), result);
        Integer version = shard.queryForObject("""
                UPDATE booking SET version = version + 1, updated_at = now() WHERE booking_id = ? RETURNING version
                """, Integer.class, booking);
        shard.update("""
                INSERT INTO booking_status_history (booking_id, version, change_kind, from_status, to_status, actor)
                VALUES (?, ?, 'PAYMENT', ?, ?, 'SYSTEM')
                """, booking, version, bookingStatus, bookingStatus);
        outcomes.enqueue(id, booking);
    }

    /** Each kind of operation has its own reference, so one never overwrites another. */
    private static void updatePayment(JdbcTemplate shard, UUID booking, String type, Result result) {
        String reference = result.providerOperationReference();
        switch (type) {
            // Pay-now: the customer's payment itself stays SUCCEEDED. The return is a payment of its own.
            case "RETURN_PAYOUT" -> shard.update("""
                    UPDATE payment SET return_payout_reference = ?, updated_at = now() WHERE booking_id = ?
                    """, reference, booking);
            case "REFUND" -> shard.update("""
                    UPDATE payment SET status = ?, refund_reference = ?, updated_at = now() WHERE booking_id = ?
                    """, result.status().equals("SUCCEEDED") ? "REFUNDED" : "REFUND_FAILED", reference, booking);
            // A filled release_reference means that the money was released, and the status stays (contract §4.11).
            case "RELEASE" -> {
                if (result.status().equals("SUCCEEDED")) {
                    shard.update("UPDATE payment SET release_reference = ?, updated_at = now() WHERE booking_id = ?",
                            reference, booking);
                }
            }
            default -> throw new IllegalStateException("PP never asks for a " + type);
        }
    }
}
