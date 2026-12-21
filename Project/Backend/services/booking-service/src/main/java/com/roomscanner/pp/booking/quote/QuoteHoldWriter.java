package com.roomscanner.pp.booking.quote;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** PP-08 local writes after request replay, guest validation and pricing. No partner calls under lock. */
final class QuoteHoldWriter {
    record Price(String membership, UUID packageId, BigDecimal percent, long subtotal, long discount, String currency) {
        Price {
            if (discount < 0 || discount > subtotal) {
                throw new IllegalArgumentException("Invalid quote amounts");
            }
        }
    }

    record Hold(UUID quoteId, Instant expiresAt) {}

    private final JdbcTemplate shard;
    private final TransactionTemplate transaction;

    QuoteHoldWriter(JdbcTemplate shard) {
        this.shard = shard;
        transaction = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
    }

    Hold hold(UUID branch, QuoteRequest request, Price price) {
        UUID room = Objects.requireNonNull(request.locatorId(), "resolved room");
        return transaction.execute(status -> {
            // Different request IDs can target the same stay before either has inserted a quote.
            shard.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class,
                    request.platformId() + "/" + request.customerId() + "/" + room
                            + "/" + request.checkIn() + "/" + request.checkOut());
            releasePrevious(room, request);
            HoldInventory.reserve(shard, branch, room, request.checkIn(), request.checkOut(), request.quantity());
            Hold hold = insertQuote(branch, room, request, price);
            int recorded = shard.update("""
                    INSERT INTO quote_hold_night (quote_id, room_id, stay_date, quantity)
                    SELECT ?, room_id, stay_date, ? FROM room_inventory_day
                    WHERE room_id = ? AND stay_date >= ? AND stay_date < ?
                    """, hold.quoteId(), request.quantity(), room, request.checkIn(), request.checkOut());
            if (recorded != ChronoUnit.DAYS.between(request.checkIn(), request.checkOut())) {
                throw new DataIntegrityViolationException("Incomplete nightly ledger for the new hold");
            }
            return hold;
        });
    }

    private Hold insertQuote(UUID branch, UUID room, QuoteRequest r, Price price) {
        // Use one database timestamp after the inventory locks, even in a long-running caller transaction.
        return shard.queryForObject("""
                INSERT INTO booking_quote (quote_id, platform_code, quote_request_id, request_hash, customer_id,
                    provider_id, branch_id, room_id, check_in, check_out, quantity, adults, children, membership,
                    discount_package_id, discount_percent, subtotal_amount, discount_amount, total_amount,
                    currency, hold_status, created_at, expires_at)
                SELECT ?, ?, ?, ?, ?, provider_id, branch_id, room_id, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    'HELD', statement_timestamp(), statement_timestamp() + interval '10 minutes'
                FROM room_snapshot WHERE room_id = ? AND branch_id = ?
                RETURNING quote_id, expires_at
                """, (rs, i) -> new Hold(rs.getObject("quote_id", UUID.class), rs.getTimestamp("expires_at").toInstant()),
                UUID.randomUUID(), r.platformId(), r.quoteRequestId(), r.stayHash(), r.customerId(),
                r.checkIn(), r.checkOut(), r.quantity(), r.adults(), r.children(), price.membership(),
                price.packageId(), price.percent(), price.subtotal(), price.discount(), price.subtotal() - price.discount(),
                price.currency(), room, branch);
    }

    private void releasePrevious(UUID room, QuoteRequest r) {
        var previous = shard.queryForList("""
                UPDATE booking_quote SET hold_status = 'RELEASED', released_at = statement_timestamp(),
                    release_reason = 'REPLACED'
                WHERE platform_code = ? AND customer_id = ? AND room_id = ? AND check_in = ? AND check_out = ?
                  AND hold_status = 'HELD' AND quote_request_id <> ?
                RETURNING quote_id
                """, UUID.class, r.platformId(), r.customerId(), room, r.checkIn(), r.checkOut(), r.quoteRequestId());
        if (previous.isEmpty()) {
            return;
        }
        releaseNights(shard, previous.getFirst(), r.checkIn(), r.checkOut());
    }

    static void releaseNights(JdbcTemplate shard, UUID quote, LocalDate arrival, LocalDate departure) {
        int released = shard.update("""
                WITH locked AS (
                    SELECT d.room_id, d.stay_date, n.quantity FROM quote_hold_night n
                    JOIN room_inventory_day d USING (room_id, stay_date)
                    WHERE n.quote_id = ? AND n.stay_date >= ? AND n.stay_date < ?
                    ORDER BY d.stay_date FOR UPDATE OF d
                )
                UPDATE room_inventory_day d SET held_quantity = d.held_quantity - locked.quantity
                FROM locked WHERE d.room_id = locked.room_id AND d.stay_date = locked.stay_date
                """, quote, arrival, departure);
        if (released != ChronoUnit.DAYS.between(arrival, departure)) {
            throw new DataIntegrityViolationException("Incomplete nightly ledger for hold " + quote);
        }
    }
}
