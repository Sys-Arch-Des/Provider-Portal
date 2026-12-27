package com.roomscanner.pp.booking.order;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.booking.reservation.BookingPayment;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.Reply;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Tells CP what PP decided about an order when CP lost the PP-04 reply (PP-06b, contract §4.8). It only reads, so it can
 * never create a booking. CP returns the money for {@code REJECTED}, so that answer always comes from a stored decision.
 */
@Component
class OrderLookup {
    private static final Logger log = LoggerFactory.getLogger(OrderLookup.class);

    private record Query(String platformId, String customerId, String orderId) {}
    /** A rejection is stored here only for an order without a shard: its quote does not exist. */
    private record Claim(int shard, String rejection) {}

    private final BookingDatabases databases;

    OrderLookup(BookingDatabases databases) {
        this.databases = databases;
    }

    Reply<OrderLookupReply> handlePayload(JsonNode payload) {
        Query query;
        try {
            query = new Query(id(payload, "platformId", 64), id(payload, "customerId", 128), id(payload, "orderId", 128));
        } catch (IllegalArgumentException invalid) {
            log.error("PP-06b message refused: {}", invalid.getMessage());
            return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid lookup request");
        }
        try {
            return Reply.ok(find(query));
        } catch (DataAccessException failure) {
            // As in PP-04: the class name only, and an error when asking again will not help.
            log.atLevel(failure instanceof NonTransientDataAccessException ? Level.ERROR : Level.WARN)
                    .log("PP-06b order {}/{} not looked up ({})", query.platformId(), query.orderId(),
                            failure.getClass().getSimpleName());
            return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Order lookup temporarily unavailable");
        }
    }

    /** The same limits as in PP-04, so PP can look up every order it accepts and nothing else. */
    private static String id(JsonNode payload, String field, int limit) {
        JsonNode value = payload.path(field);
        String text = value.isTextual() ? value.textValue() : "";
        if (text.isBlank() || text.indexOf('\0') >= 0 || text.codePointCount(0, text.length()) > limit) {
            throw new IllegalArgumentException("Invalid PP-06b field " + field);
        }
        return text;
    }

    /**
     * PP-04 claims the order in the directory before it decides, so the claim always leads to the decision. An order of
     * another customer looks the same as an order that does not exist.
     */
    private OrderLookupReply find(Query query) {
        // The shard is read after this query ends: a stuck shard must not keep a directory connection.
        Claim claim = databases.directory().query("""
                SELECT shard_id, rejection_code FROM command_dispatch
                WHERE origin_platform_code = ? AND command_type = 'PP-04' AND business_key = ? AND verified_customer_id = ?
                """, row -> row.next() ? new Claim(row.getInt("shard_id"), row.getString("rejection_code")) : null,
                query.platformId(), query.orderId(), query.customerId());
        if (claim == null) {
            return OrderLookupReply.unknown(query.orderId());
        }
        return claim.rejection() != null
                ? OrderLookupReply.rejected(query.orderId(), Rejection.valueOf(claim.rejection()))
                : decision(shard(claim.shard()), query);
    }

    private JdbcTemplate shard(int number) {
        ShardId id = ShardId.of(number);
        if (!databases.shardIds().contains(id)) {
            log.error("PP-06b claim names shard {} that is not configured", number);
            throw new DataRetrievalFailureException("Shard is not configured");
        }
        return databases.shard(id);
    }

    /** No lock: while PP-04 is still deciding, its row is not visible and the answer is {@code UNKNOWN}. */
    private static OrderLookupReply decision(JdbcTemplate shard, Query query) {
        return shard.query("SELECT d.decision, d.error_code, b.*, " + BookingPayment.COLUMNS + """
                FROM order_decision d
                LEFT JOIN booking b ON b.booking_id = d.booking_id
                LEFT JOIN payment p ON p.booking_id = d.booking_id
                WHERE d.platform_code = ? AND d.order_id = ? AND d.customer_id = ?
                """, row -> {
            if (!row.next()) {
                return OrderLookupReply.unknown(query.orderId());
            }
            if ("REJECTED".equals(row.getString("decision"))) {
                return OrderLookupReply.rejected(query.orderId(), Rejection.valueOf(row.getString("error_code")));
            }
            if (row.getString("cp_payment_id") == null) {
                log.error("PP-06b accepted order {}/{} has no payment", query.platformId(), query.orderId());
                throw new DataRetrievalFailureException("Accepted order without a payment");
            }
            return OrderLookupReply.accepted(summary(row));
        }, query.platformId(), query.orderId(), query.customerId());
    }

    private static OrderLookupReply.BookingSummary summary(ResultSet row) throws SQLException {
        String status = row.getString("status");
        Timestamp reviewFrom = row.getTimestamp("review_eligible_from");
        return new OrderLookupReply.BookingSummary(row.getString("booking_id"), row.getString("order_id"),
                row.getString("platform_code"), row.getString("provider_id"), null, row.getString("branch_id"), null,
                row.getString("room_id"), row.getString("room_name"),
                row.getObject("check_in", LocalDate.class), row.getObject("check_out", LocalDate.class),
                row.getInt("quantity"), row.getInt("adults"), row.getInt("children"), row.getInt("version"), status,
                new Money(row.getLong("total_amount"), row.getString("currency")),
                BookingPayment.from(row), reviewFrom == null ? null : reviewFrom.toInstant(),
                BookingPayment.reviewEligibility(status), row.getString("property_timezone"));
    }
}
