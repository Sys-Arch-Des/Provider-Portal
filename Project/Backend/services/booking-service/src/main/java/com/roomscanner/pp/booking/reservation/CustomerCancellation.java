package com.roomscanner.pp.booking.reservation;

import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.booking.reservation.BookingCancellation.Canceller;
import com.roomscanner.pp.booking.reservation.ReceptionistBookingApi.BookingChange;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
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
 * The customer cancels their booking through CP (PP-05, contract §4.7). CP resends until it gets an answer, so a
 * cancellation is stored with its answer. A refusal is not: a booking that cannot be cancelled now never can be later.
 */
@Component
class CustomerCancellation {

    private static final Logger log = LoggerFactory.getLogger(CustomerCancellation.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    record Cancelled(String bookingId, int reservationVersion, String bookingStatus, BookingPayment payment) {}

    private record Request(String cancellationId, String platformId, String bookingId, String customerId, String reason) {
        String hash() {
            return RequestHash.of(bookingId, customerId, reason);
        }
    }

    private record Owner(String platformId, String customerId) {}

    private record Stored(String requestHash, String result) {}

    private final BookingDatabases databases;
    private final ShardRouter router;
    private final BookingCancellation cancellation;

    CustomerCancellation(BookingDatabases databases, ShardRouter router, BookingCancellation cancellation) {
        this.databases = databases;
        this.router = router;
        this.cancellation = cancellation;
    }

    Reply<Cancelled> handlePayload(JsonNode payload) {
        Request request;
        try {
            request = new Request(text(payload, "cancellationId", 128), text(payload, "platformId", 64),
                    text(payload, "bookingId", 128), text(payload, "customerId", 128), reason(payload.path("reason")));
        } catch (IllegalArgumentException invalid) {
            log.error("PP-05 message refused: {}", invalid.getMessage());
            return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid cancellation request");
        }
        UUID booking;
        try {
            booking = UUID.fromString(request.bookingId());
        } catch (IllegalArgumentException notOurs) {
            return refused(BookingRefused.notFound());
        }
        try {
            ShardId id = router.shardForBooking(booking);
            JdbcTemplate shard = databases.shard(id);
            var tx = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
            return tx.execute(status -> cancel(id, shard, booking, request));
        } catch (UnknownBookingReferenceException unknown) {
            return refused(BookingRefused.notFound());
        } catch (BookingRefused refusal) {
            return refused(refusal);
        } catch (DataAccessException | TransactionException | ShardUnavailableException failure) {
            log.atLevel(failure instanceof NonTransientDataAccessException || failure instanceof ShardUnavailableException
                            ? Level.ERROR : Level.WARN)
                    .log("PP-05 booking {} not cancelled ({})", booking, failure.getClass().getSimpleName());
            return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Cancellation temporarily unavailable");
        }
    }

    private Reply<Cancelled> cancel(ShardId id, JdbcTemplate shard, UUID booking, Request request) {
        // Two attempts wait for each other on this lock; the second one then finds the stored answer.
        Owner owner = shard.query("SELECT platform_code, customer_id FROM booking WHERE booking_id = ? FOR UPDATE",
                        (row, index) -> new Owner(row.getString("platform_code"), row.getString("customer_id")), booking)
                .stream().findFirst().orElseThrow(BookingRefused::notFound);
        Stored stored = shard.query("""
                        SELECT request_hash, result::text FROM cancellation_command
                        WHERE platform_code = ? AND cancellation_id = ?
                        """, (row, index) -> new Stored(row.getString("request_hash"), row.getString("result")),
                request.platformId(), request.cancellationId()).stream().findFirst().orElse(null);
        if (stored != null) {
            return stored.requestHash().equals(request.hash()) ? Reply.ok(read(stored.result()))
                    : Reply.failed(ErrorCode.IDEMPOTENCY_CONFLICT, "The cancellation was already sent with other content");
        }
        if (!owner.platformId().equals(request.platformId())) {
            throw BookingRefused.notFound();
        }
        if (!owner.customerId().equals(request.customerId())) {
            throw BookingRefused.notOwner();
        }
        BookingChange change = cancellation.cancel(id, shard, booking, Canceller.CUSTOMER, request.reason());
        BookingPayment payment = shard.queryForObject("SELECT " + BookingPayment.COLUMNS
                + " FROM payment p WHERE p.booking_id = ?", (row, index) -> BookingPayment.from(row), booking);
        var cancelled = new Cancelled(booking.toString(), change.reservationVersion(), change.bookingStatus(), payment);
        shard.update("""
                INSERT INTO cancellation_command (platform_code, cancellation_id, booking_id, request_hash, result)
                VALUES (?, ?, ?, ?, ?::jsonb)
                """, request.platformId(), request.cancellationId(), booking, request.hash(), write(cancelled));
        return Reply.ok(cancelled);
    }

    private static Reply<Cancelled> refused(BookingRefused refusal) {
        return Reply.failed(refusal.code(), refusal.getMessage(), false);
    }

    /** NUL is refused because PostgreSQL cannot store it. */
    private static String text(JsonNode payload, String field, int limit) {
        JsonNode value = payload.path(field);
        String text = value.isTextual() ? value.textValue() : "";
        if (text.isBlank() || text.length() > limit || text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid PP-05 field " + field);
        }
        return text;
    }

    /** Unlike the receptionist, the customer need not give one. */
    private static String reason(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        String text = value.isTextual() ? value.textValue().strip() : null;
        if (text == null || text.length() > BookingCancellation.MAX_REASON_LENGTH || text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid PP-05 field reason");
        }
        return text.isEmpty() ? null : text;
    }

    private static String write(Cancelled answer) {
        try {
            return JSON.writeValueAsString(answer);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Cancelled read(String answer) {
        try {
            return JSON.readValue(answer, Cancelled.class);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
