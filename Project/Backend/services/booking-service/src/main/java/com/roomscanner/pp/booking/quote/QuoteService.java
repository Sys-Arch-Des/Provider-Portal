package com.roomscanner.pp.booking.quote;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.booking.quote.CustomerMembership.Tier;
import com.roomscanner.pp.booking.quote.DiscountClient.RoomDiscount;
import com.roomscanner.pp.booking.quote.QuoteDirectory.Bound;
import com.roomscanner.pp.booking.quote.QuoteDirectory.Rejected;
import com.roomscanner.pp.booking.quote.QuoteResponse.Money;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.Reply;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

final class QuoteService {
    private static final Logger log = LoggerFactory.getLogger(QuoteService.class);

    /**
     * Local writes only. The writer participates in the caller's shard transaction.
     * It throws {@link QuoteRejected} for a final business answer such as {@code ROOM_NOT_AVAILABLE}.
     */
    interface HoldWriter {
        void hold(JdbcTemplate shard, QuoteRequest request, Bound route, QuoteDiscount discount);
    }

    /** CP-04, see {@link MembershipClient#lookUp}. */
    interface MembershipLookup {
        CustomerMembership lookUp(String customerId);
    }

    /** PP-DISCOUNT-QUOTE, see {@link DiscountClient#lookUp}. */
    interface DiscountLookup {
        RoomDiscount lookUp(UUID roomId, UUID providerId);
    }

    private final QuoteDirectory directory;
    private final BookingDatabases databases;
    private final MembershipLookup memberships;
    private final DiscountLookup discounts;
    private final HoldWriter writer;
    private final Clock clock;
    private final Map<ShardId, TransactionTemplate> transactions = new HashMap<>();

    QuoteService(QuoteDirectory directory, BookingDatabases databases, MembershipLookup memberships,
            DiscountLookup discounts, HoldWriter writer, Clock clock) {
        this.directory = directory;
        this.databases = databases;
        this.memberships = memberships;
        this.discounts = discounts;
        this.writer = writer;
        this.clock = clock;
        for (ShardId id : databases.shardIds()) {
            var shard = databases.shard(id);
            var template = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
            template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            transactions.put(id, template);
        }
    }

    Reply<QuoteResponse> handlePayload(EnvelopeCodec codec, JsonNode payload) {
        // Reject coercion before a malformed payload can consume a valid business key.
        for (String field : new String[] {"quoteRequestId", "platformId", "customerId", "roomId", "checkIn", "checkOut"}) {
            if (!payload.path(field).isTextual()) {
                return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid identifier or date");
            }
        }
        // Jackson otherwise coerces missing children to zero and fractional counts to integers.
        for (String field : new String[] {"quantity", "adults", "children"}) {
            if (!payload.path(field).isIntegralNumber() || !payload.path(field).canConvertToInt()) {
                return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid guest or room count");
            }
        }
        QuoteRequest request;
        try {
            request = codec.convert(payload, QuoteRequest.class);
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid quote request");
        }
        return handle(request);
    }

    Reply<QuoteResponse> handle(QuoteRequest request) {
        try {
            var claim = directory.claim(request);
            if (claim instanceof Rejected rejection) {
                return Reply.failed(rejection.code(), "Quote request rejected", false);
            }
            Bound route = (Bound) claim;
            var tx = transactions.get(route.shard());
            if (tx == null) {
                log.error("PP-08 bound to shard {} that is not configured", route.shard());
                return unavailable();
            }
            JdbcTemplate shard = databases.shard(route.shard());
            // Replay fast path: a resend of a stored quote never asks CP again.
            QuoteResponse stored = find(shard, request, route);
            if (stored != null) {
                return answer(stored, route);
            }
            checkRoomAndGuests(shard, request); // a final answer must not depend on CP being up
            // Outside the transaction: the lookups can take 3 s together, and no lock or connection may wait for them.
            QuoteDiscount discount = discountFor(shard, request);
            QuoteResponse held = tx.execute(status -> {
                // A hash collision only serializes unrelated keys. The next statement sees the winner's commit.
                shard.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?), hashtext(?))",
                        Object.class, request.platformId(), request.quoteRequestId());
                QuoteResponse quote = find(shard, request, route);
                if (quote == null) {
                    checkRoomAndGuests(shard, request); // the room may have changed during the lookups
                    writer.hold(shard, request, route, discount);
                    quote = find(shard, request, route);
                    if (quote == null) {
                        throw new DataRetrievalFailureException("Missing quote after hold");
                    }
                }
                return quote;
            });
            return answer(held, route);
        } catch (QuoteRejected rejected) {
            return Reply.failed(rejected.code(), rejected.getMessage(), false);
        } catch (QuoteUnavailable missing) {
            log.warn("PP-08 quote temporarily unavailable: {}", missing.getMessage());
            return unavailable();
        } catch (DataAccessException | TransactionException failure) {
            // Class names only: a database message can carry request values.
            log.warn("PP-08 quote temporarily unavailable ({})", failure.getClass().getSimpleName());
            return unavailable();
        } catch (ArithmeticException tooLarge) {
            log.error("PP-08 subtotal of room {} does not fit in 64 bits; check its price", request.roomId());
            return unavailable();
        }
    }

    /**
     * CP must never get a quote that PP-04 cannot find: it would reject a paid order as {@code QUOTE_NOT_FOUND}.
     * If the directory fails here, the hold stays and CP's resend comes back through the stored quote to this step.
     */
    private Reply<QuoteResponse> answer(QuoteResponse quote, Bound route) {
        directory.recordQuote(UUID.fromString(quote.quoteId()), route);
        return Reply.ok(quote);
    }

    /** Contract §4.3 step 3. A Discount Service outage blocks a quote only for a customer who may have a discount. */
    private QuoteDiscount discountFor(JdbcTemplate shard, QuoteRequest request) {
        CustomerMembership membership = memberships.lookUp(request.customerId());
        if (!membership.isPremiumAt(clock.instant())) {
            return QuoteDiscount.STANDARD;
        }
        UUID provider = shard.queryForObject("SELECT provider_id FROM room_snapshot WHERE room_id = ?", UUID.class,
                request.locatorId());
        RoomDiscount found = discounts.lookUp(request.locatorId(), provider);
        return new QuoteDiscount(Tier.PREMIUM, provider, found.discountPackageId(), found.discountPercent());
    }

    /**
     * Contract §4.3 step 2: the room is open for the stay, and the guest rules apply once (capacity is per room).
     * Check-in is today or later at the property (CP contract D27), whatever the date is in UTC.
     */
    private void checkRoomAndGuests(JdbcTemplate shard, QuoteRequest request) {
        int guests = request.adults() + request.children();
        if (request.quantity() > guests) {
            throw new QuoteRejected("QUANTITY_EXCEEDS_GUESTS", "More rooms than guests");
        }
        Integer capacity = shard.query("""
                SELECT capacity,
                    CAST(? AS date) < CAST(CAST(? AS timestamptz) AT TIME ZONE timezone AS date) AS check_in_past,
                """ + HoldInventory.OPEN_FOR_STAY + "FROM room_snapshot WHERE room_id = ?", rs -> {
            if (!rs.next()) {
                // The directory knows the room but its snapshot is not here yet: a lag, not an answer about the room.
                throw new DataRetrievalFailureException("No room snapshot for a directory-bound room");
            }
            if (rs.getBoolean("check_in_past")) {
                throw new QuoteRejected(ErrorCode.VALIDATION_ERROR.name(), "Check-in is in the past");
            }
            if (!rs.getBoolean("open_for_stay")) {
                throw HoldInventory.roomNotAvailable();
            }
            return rs.getInt("capacity");
        }, request.checkIn(), Timestamp.from(clock.instant()), request.checkIn(), request.checkOut().minusDays(1),
                request.locatorId());
        if ((long) request.quantity() * capacity < guests) {
            throw new QuoteRejected("GUESTS_EXCEED_CAPACITY", "The guests do not fit in the requested rooms");
        }
    }

    private static Reply<QuoteResponse> unavailable() {
        return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Quote temporarily unavailable");
    }

    private static QuoteResponse find(JdbcTemplate shard, QuoteRequest request, Bound route) {
        return shard.query("""
                SELECT * FROM booking_quote
                WHERE platform_code = ? AND quote_request_id = ?
                """, rs -> {
            if (!rs.next()) {
                return null;
            }
            if (!request.customerId().equals(rs.getString("customer_id"))
                    || !route.requestHash().equals(rs.getString("request_hash"))
                    || !route.branchId().equals(rs.getObject("branch_id", UUID.class))
                    || !request.roomId().equals(rs.getString("room_id"))
                    || !request.checkIn().equals(rs.getObject("check_in", LocalDate.class))
                    || !request.checkOut().equals(rs.getObject("check_out", LocalDate.class))
                    || request.quantity() != rs.getInt("quantity")
                    || request.adults() != rs.getInt("adults")
                    || request.children() != rs.getInt("children")) {
                log.error("PP-08 stored quote does not match its directory claim ({}/{})",
                        request.platformId(), request.quoteRequestId());
                throw new DataRetrievalFailureException("Stored quote does not match directory claim");
            }
            String currency = rs.getString("currency");
            return new QuoteResponse(rs.getString("quote_id"), request.quoteRequestId(), request.platformId(),
                    rs.getString("provider_id"), rs.getString("branch_id"), rs.getString("room_id"),
                    request.checkIn(), request.checkOut(), request.quantity(), request.adults(), request.children(),
                    rs.getString("membership"), rs.getString("discount_package_id"),
                    new Money(rs.getLong("subtotal_amount"), currency),
                    new Money(rs.getLong("discount_amount"), currency),
                    new Money(rs.getLong("total_amount"), currency),
                    rs.getTimestamp("expires_at").toInstant(), "HELD");
        }, request.platformId(), request.quoteRequestId());
    }
}
