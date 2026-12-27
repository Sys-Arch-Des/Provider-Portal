package com.roomscanner.pp.booking.quote;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.booking.shard.ShardUnavailableException;
import com.roomscanner.pp.booking.shard.UnknownBookingReferenceException;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.Reply;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Frees the rooms of a quote that CP no longer needs, before its ten minutes are over (PP-10, contract §4.4). Only a quote
 * that is still {@code HELD} changes; every other quote is answered with its state, so a resend is safe.
 */
@Component
class HoldRelease {
    private static final Logger log = LoggerFactory.getLogger(HoldRelease.class);
    private static final Set<String> REASONS = Set.of("CUSTOMER_ABANDONED", "ORDER_CLOSED_NO_PAYMENT", "ADMIN_ABORTED");

    record Released(String quoteId, String holdStatus) {}

    private record Request(String quoteId, String quoteRequestId, String customerId, String reason) {}

    private final ShardRouter router;
    private final BookingDatabases databases;
    private final HoldExpiry holds;

    HoldRelease(ShardRouter router, BookingDatabases databases, HoldExpiry holds) {
        this.router = router;
        this.databases = databases;
        this.holds = holds;
    }

    Reply<Released> handlePayload(JsonNode payload) {
        Request request;
        try {
            text(payload, "idempotencyKey"); // required by the contract; the quote itself makes a resend safe
            request = new Request(text(payload, "quoteId"), text(payload, "quoteRequestId"), text(payload, "customerId"),
                    text(payload, "reasonCode"));
            if (!REASONS.contains(request.reason())) {
                throw new IllegalArgumentException("Invalid PP-10 field reasonCode");
            }
        } catch (IllegalArgumentException invalid) {
            log.warn("PP-10 message refused: {}", invalid.getMessage());
            return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid release request");
        }
        UUID quote = locatorId(request.quoteId());
        if (quote == null) {
            return notFound();
        }
        try {
            return release(databases.shard(router.shardForQuote(quote)), quote, request);
        } catch (UnknownBookingReferenceException unknown) {
            return notFound(); // PP-08 stores the locator before it answers, so CP cannot know a quote without one
        } catch (DataAccessException | TransactionException | ShardUnavailableException failure) {
            log.atLevel(failure instanceof NonTransientDataAccessException || failure instanceof ShardUnavailableException
                            ? Level.ERROR : Level.WARN)
                    .log("PP-10 quote {} not released ({})", quote, failure.getClass().getSimpleName());
            return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Release temporarily unavailable");
        }
    }

    private Reply<Released> release(JdbcTemplate shard, UUID quote, Request request) {
        var tx = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
        return tx.execute(status -> {
            // These columns never change, so a wrong request is refused without waiting for the lock. No row throws: the
            // directory knows the quote, so this shard is behind.
            boolean owned = shard.queryForObject(
                    "SELECT customer_id = ? AND quote_request_id = ? FROM booking_quote WHERE quote_id = ?",
                    Boolean.class, request.customerId(), request.quoteRequestId(), quote);
            if (!owned) {
                log.warn("PP-10 for quote {} names another customer or quote request", quote);
                return notFound();
            }
            if (holds.lock(shard, quote) == HoldExpiry.Decision.HELD) {
                shard.query("SELECT check_in, check_out FROM booking_quote WHERE quote_id = ?", row -> {
                    QuoteHoldWriter.releaseNights(shard, quote, row.getObject("check_in", LocalDate.class),
                            row.getObject("check_out", LocalDate.class));
                }, quote);
                shard.update("""
                        UPDATE booking_quote SET hold_status = 'RELEASED', released_at = statement_timestamp(),
                            release_reason = ?
                        WHERE quote_id = ?
                        """, request.reason(), quote);
            }
            return Reply.ok(new Released(quote.toString(), shard.queryForObject(
                    "SELECT hold_status FROM booking_quote WHERE quote_id = ?", String.class, quote)));
        });
    }

    private static Reply<Released> notFound() {
        return Reply.failed("QUOTE_NOT_FOUND", "The quote does not exist.", false);
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (!value.isTextual() || value.textValue().isBlank() || value.textValue().indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid PP-10 field " + field);
        }
        return value.textValue();
    }

    /** CP treats IDs as opaque. Only a canonical UUID can be one of PP's quotes. */
    private static UUID locatorId(String quoteId) {
        try {
            UUID id = UUID.fromString(quoteId);
            return id.toString().equals(quoteId) ? id : null;
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
