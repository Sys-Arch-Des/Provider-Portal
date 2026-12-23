package com.roomscanner.pp.booking.reservation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;
import org.springframework.stereotype.Component;

/**
 * Tells CP how a booking stands now (CP-01, contract §4.10). Not used for PP-04: its reply already carries version 1.
 */
@Component
class BookingOutcomes {

    /** The whole booking as CP keeps it, not only what changed. */
    record Outcome(String bookingId, String orderId, String customerId, String platformId, String providerId,
                   String branchId, int reservationVersion, String status, Instant reviewEligibleFrom,
                   String reviewEligibilityStatus, String propertyTimeZone, BookingPayment payment, Instant updatedAt) {}

    private final BookingDatabases databases;
    private final EnvelopeCodec codec;

    BookingOutcomes(BookingDatabases databases, EnvelopeCodec codec) {
        this.databases = databases;
        this.codec = codec;
    }

    /**
     * Stores the snapshot in the shard's outbox, in the caller's transaction on that shard, so CP hears of the change
     * only if it commits. Call it last, once per change: CP ignores a snapshot whose {@code version} is not higher.
     */
    void enqueue(ShardId id, UUID bookingId) {
        var shard = databases.shard(id);
        Outcome outcome = shard.queryForObject("SELECT b.*, " + BookingPayment.COLUMNS + """
                FROM booking b JOIN payment p USING (booking_id) WHERE b.booking_id = ?
                """, (row, index) -> outcome(row), bookingId);
        var event = KafkaOperations.CP_01_BOOKING_OUTCOME;
        new OutboxWriter(shard, codec).enqueueEvent(event.topic(), outcome.bookingId(), event.type(), outcome);
    }

    private static Outcome outcome(ResultSet row) throws SQLException {
        Timestamp reviewFrom = row.getTimestamp("review_eligible_from");
        return new Outcome(row.getString("booking_id"), row.getString("order_id"), row.getString("customer_id"),
                row.getString("platform_code"), row.getString("provider_id"), row.getString("branch_id"),
                row.getInt("version"), row.getString("status"), reviewFrom == null ? null : reviewFrom.toInstant(),
                BookingPayment.reviewEligibility(row.getString("status")), row.getString("property_timezone"),
                BookingPayment.from(row), row.getTimestamp("updated_at").toInstant());
    }
}
