package com.roomscanner.pp.booking.order;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.booking.order.OrderDirectory.Bound;
import com.roomscanner.pp.booking.order.OrderDirectory.Conflict;
import com.roomscanner.pp.booking.order.OrderDirectory.Rejected;
import com.roomscanner.pp.booking.quote.HoldExpiry;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.Reply;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Decides a paid order once (PP-04, contract §4.5). CP returns the money for a rejection, so a technical failure is
 * always {@code TEMPORARILY_UNAVAILABLE} and never a decision.
 */
final class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final Set<String> VERIFIED = Set.of("SUCCEEDED", "CAPTURED_HELD"); // pay-now, escrow
    private static final Set<String> PAYMENT_PROVIDERS = Set.of("VNPAY", "PAYPAL");
    private static final BigDecimal MAX_FX_RATE = new BigDecimal("9999999999"); // payment.fx_rate is numeric(20, 10)

    /**
     * Turns the hold into a booking, see {@link ReservationWriter}. Runs in the decision's shard transaction, with the
     * quote locked and still held. It must write the booking, the payment and the {@code ACCEPTED} row of {@code order_decision}.
     */
    interface BookingWriter {
        void accept(JdbcTemplate shard, OrderRequest order, Bound route);
    }

    private final OrderDirectory directory;
    private final BookingDatabases databases;
    private final HoldExpiry holds;
    private final BookingWriter writer;
    private final Map<ShardId, TransactionTemplate> transactions = new HashMap<>();

    OrderService(OrderDirectory directory, BookingDatabases databases, HoldExpiry holds, BookingWriter writer) {
        this.directory = directory;
        this.databases = databases;
        this.holds = holds;
        this.writer = writer;
        for (ShardId id : databases.shardIds()) {
            var shard = databases.shard(id);
            var template = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
            template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            transactions.put(id, template);
        }
    }

    Reply<OrderReply> handlePayload(EnvelopeCodec codec, JsonNode payload) {
        OrderRequest order;
        try {
            order = OrderRequest.from(codec, payload);
        } catch (IllegalArgumentException invalid) {
            // CP cannot settle this order until someone fixes the message, so it must be visible here.
            log.error("PP-04 message refused: {}", invalid.getMessage());
            return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid booking request");
        }
        return handle(order);
    }

    Reply<OrderReply> handle(OrderRequest order) {
        try {
            return switch (directory.claim(order)) {
                case Conflict conflict -> Reply.failed(ErrorCode.IDEMPOTENCY_CONFLICT,
                        "The order was already sent with other content");
                case Rejected rejected -> Reply.ok(OrderReply.rejected(order.orderId(), Rejection.valueOf(rejected.code())));
                case Bound route -> decide(order, route);
            };
        } catch (DataAccessException | TransactionException failure) {
            // Class names only: a database message can carry request values. A non-transient failure can hit every
            // resend, so a paid order would wait until someone looks.
            log.atLevel(failure instanceof NonTransientDataAccessException ? Level.ERROR : Level.WARN)
                    .log("PP-04 order {}/{} undecided ({})", order.platformId(), order.orderId(),
                            failure.getClass().getSimpleName());
            return unavailable();
        }
    }

    private Reply<OrderReply> decide(OrderRequest order, Bound route) {
        var tx = transactions.get(route.shard());
        if (tx == null) {
            log.error("PP-04 bound to shard {} that is not configured", route.shard());
            return unavailable();
        }
        JdbcTemplate shard = databases.shard(route.shard());
        OrderReply reply = tx.execute(status -> {
            // Two attempts of one order wait for each other here; the second reads the first one's decision.
            shard.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?), hashtext(?))",
                    Object.class, "PP-04/" + order.platformId(), order.orderId());
            OrderReply stored = find(shard, order, route);
            if (stored != null) {
                return stored; // before the expiry check: an accepted order stays accepted (contract §4.5, step 1)
            }
            Rejection rejection = check(shard, order);
            if (rejection == null) {
                writer.accept(shard, order, route);
            } else {
                reject(shard, order, route, rejection);
            }
            OrderReply decision = find(shard, order, route);
            if (decision == null) {
                throw new DataRetrievalFailureException("Missing decision after the write");
            }
            if (decision instanceof OrderReply.Accepted accepted) {
                // The directory is another database, so it goes last and before the commit: no booking exists without
                // its locator. If the commit then fails, the locator points to no booking, which harms nothing.
                directory.recordBooking(UUID.fromString(accepted.bookingId()), route);
            }
            return decision;
        });
        return Reply.ok(reply);
    }

    /** Contract §4.5 steps 2 to 4. Returns null when the order can become a booking; the quote is then locked. */
    private Rejection check(JdbcTemplate shard, OrderRequest order) {
        // The compared columns never change, so they can be read before the lock.
        Rejection mismatch = shard.query("SELECT * FROM booking_quote WHERE quote_id = ?", quote -> {
            if (!quote.next()) {
                // The directory knows the quote, so this shard is behind. That is not an answer about the quote.
                throw new DataRetrievalFailureException("No quote on its shard");
            }
            return sameStay(order, quote) ? checkPayment(order, quote) : Rejection.QUOTE_MISMATCH;
        }, order.locatorId());
        if (mismatch != null) {
            return mismatch; // the hold stays: a wrong order must not cost another customer their rooms
        }
        // Before the hold, so CP sees the real reason and not "expired": this money already pays for another booking.
        // Two orders with one capture at the same moment are stopped by the unique columns of payment.
        Boolean used = shard.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM payment WHERE cp_payment_id = ? OR capture_reference = ?)",
                Boolean.class, order.cpPaymentId(), order.captureReference());
        if (Boolean.TRUE.equals(used)) {
            return Rejection.CAPTURE_ALREADY_USED;
        }
        return switch (holds.lockForPayment(shard, order.locatorId())) {
            case HELD -> null;
            case QUOTE_EXPIRED -> Rejection.QUOTE_EXPIRED;
            case QUOTE_ALREADY_USED -> Rejection.QUOTE_ALREADY_USED;
            case QUOTE_NOT_FOUND -> throw new DataRetrievalFailureException("The quote disappeared during the check");
        };
    }

    private static boolean sameStay(OrderRequest order, ResultSet quote) throws SQLException {
        return order.customerId().equals(quote.getString("customer_id"))
                && order.platformId().equals(quote.getString("platform_code"))
                && order.quoteRequestId().equals(quote.getString("quote_request_id"))
                && order.roomId().equals(quote.getString("room_id"))
                && order.branchId().equals(quote.getString("branch_id"))
                && order.providerId().equals(quote.getString("provider_id"))
                && order.checkIn().equals(quote.getObject("check_in", LocalDate.class))
                && order.checkOut().equals(quote.getObject("check_out", LocalDate.class))
                && order.quantity() == quote.getInt("quantity")
                && order.adults() == quote.getInt("adults")
                && order.children() == quote.getInt("children")
                && order.membership().equals(quote.getString("membership"));
    }

    /**
     * CP converts the currency, so PP cannot check the gateway amount and rate against the quote. It only refuses
     * values that the payment row cannot store, which would otherwise fail on every resend.
     */
    private static Rejection checkPayment(OrderRequest order, ResultSet quote) throws SQLException {
        var total = new Money(quote.getLong("total_amount"), quote.getString("currency"));
        boolean matches = total.equals(order.totalAmount()) && total.equals(order.baseAmount())
                && VERIFIED.contains(order.paymentStatus())
                && PAYMENT_PROVIDERS.contains(order.paymentProvider())
                && order.gatewayAmount().amount() >= 0 && order.gatewayAmount().currency().matches("[A-Z]{3}")
                && (order.fxRate() == null || order.fxRate().abs().compareTo(MAX_FX_RATE) <= 0);
        return matches ? null : Rejection.PAYMENT_MISMATCH;
    }

    private static void reject(JdbcTemplate shard, OrderRequest order, Bound route, Rejection rejection) {
        log.warn("PP-04 order {}/{} rejected: {}", order.platformId(), order.orderId(), rejection);
        shard.update("""
                INSERT INTO order_decision (platform_code, order_id, customer_id, requested_quote_id, quote_id, branch_id,
                    request_hash, decision, error_code)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'REJECTED', ?)
                """, order.platformId(), order.orderId(), order.customerId(), order.quoteId(), order.locatorId(),
                route.branchId(), route.requestHash(), rejection.name());
    }

    /** The stored decision, or null. An accepted order comes with its booking as it is now, so status and version fit. */
    private static OrderReply find(JdbcTemplate shard, OrderRequest order, Bound route) {
        return shard.query("""
                SELECT d.customer_id AS decided_customer, d.request_hash, d.decision, d.error_code, b.*,
                    p.payment_provider, p.cp_payment_id, p.status AS payment_status, p.capture_reference,
                    p.release_reference, p.refund_reference, p.return_payout_reference, p.payout_reference,
                    COALESCE((SELECT o.status FROM payment_operation o
                        WHERE o.payment_id = p.payment_id AND o.type = 'RETURN_PAYOUT'
                        ORDER BY o.created_at DESC LIMIT 1), 'NOT_REQUIRED') AS return_payout_status
                FROM order_decision d
                LEFT JOIN booking b ON b.booking_id = d.booking_id
                LEFT JOIN payment p ON p.booking_id = d.booking_id
                WHERE d.platform_code = ? AND d.order_id = ?
                """, row -> {
            if (!row.next()) {
                return null;
            }
            boolean accepted = "ACCEPTED".equals(row.getString("decision"));
            if (!order.customerId().equals(row.getString("decided_customer"))
                    || !route.requestHash().equals(row.getString("request_hash"))
                    || accepted && row.getString("cp_payment_id") == null) {
                log.error("PP-04 stored decision does not match its claim ({}/{})", order.platformId(), order.orderId());
                throw new DataRetrievalFailureException("Stored decision does not match its claim");
            }
            return accepted ? accepted(order, row)
                    : OrderReply.rejected(order.orderId(), Rejection.valueOf(row.getString("error_code")));
        }, order.platformId(), order.orderId());
    }

    private static OrderReply accepted(OrderRequest order, ResultSet row) throws SQLException {
        String status = row.getString("status");
        Timestamp reviewFrom = row.getTimestamp("review_eligible_from");
        return new OrderReply.Accepted(order.orderId(), "ACCEPTED", row.getString("booking_id"), order.platformId(),
                row.getString("provider_id"), row.getString("branch_id"), status, row.getInt("version"),
                row.getObject("check_in", LocalDate.class), row.getObject("check_out", LocalDate.class),
                reviewFrom == null ? null : reviewFrom.toInstant(),
                Set.of("APPROVED", "COMPLETED").contains(status) ? "ELIGIBLE" : "NOT_ELIGIBLE",
                row.getString("property_timezone"),
                new OrderReply.Payment(row.getString("payment_provider"), row.getString("cp_payment_id"),
                        row.getString("payment_status"), row.getString("capture_reference"),
                        row.getString("release_reference"), row.getString("refund_reference"),
                        row.getString("return_payout_reference"), row.getString("return_payout_status"),
                        row.getString("payout_reference")),
                null);
    }

    private static Reply<OrderReply> unavailable() {
        return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Order temporarily undecided");
    }
}
