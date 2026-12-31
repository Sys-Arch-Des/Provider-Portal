package com.roomscanner.pp.booking.overview;

import static com.roomscanner.pp.booking.overview.ProviderBookingViews.moment;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import com.roomscanner.pp.booking.overview.ProviderBookingViews.ArchiveChange;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.booking.shard.UnknownBookingReferenceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The provider moves a booking that is over to the Archived tab, or back. It is the provider's own filing: the status, the
 * version, the guest and the money stay as they are, and CP is not told.
 */
@Service
class BookingArchive {

    /** Over: nothing can happen to it any more. A confirmed booking before its stay is still open with the Room. */
    private static final Set<String> ARCHIVABLE = Set.of("CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER", "COMPLETED");

    private record Current(UUID providerId, String status, int version, OffsetDateTime archivedAt) {}

    private final BookingDatabases databases;
    private final ShardRouter router;

    BookingArchive(BookingDatabases databases, ShardRouter router) {
        this.databases = databases;
        this.router = router;
    }

    /**
     * A booking that is already archived keeps its first time, so a repeated click changes nothing.
     *
     * @throws OverviewRefused 404 for an unknown or another provider's booking, 409 if the booking is not over
     */
    ArchiveChange archive(UUID providerId, UUID bookingId) {
        JdbcTemplate shard = databases.shard(shardOf(bookingId));
        return inTransaction(shard, () -> {
            Current booking = lockOwn(shard, bookingId, providerId);
            if (!ARCHIVABLE.contains(booking.status())) {
                throw OverviewRefused.notArchivable(booking.status());
            }
            OffsetDateTime archivedAt = booking.archivedAt() != null ? booking.archivedAt()
                    : shard.queryForObject("""
                            UPDATE booking SET provider_archived_at = now() WHERE booking_id = ?
                            RETURNING provider_archived_at
                            """, OffsetDateTime.class, bookingId);
            return new ArchiveChange(bookingId, booking.status(), booking.version(), moment(archivedAt));
        });
    }

    /**
     * Back to the tab of its status. Any archived booking can come back; one that is not archived stays as it is.
     *
     * @throws OverviewRefused 404 for an unknown or another provider's booking
     */
    ArchiveChange unarchive(UUID providerId, UUID bookingId) {
        JdbcTemplate shard = databases.shard(shardOf(bookingId));
        return inTransaction(shard, () -> {
            Current booking = lockOwn(shard, bookingId, providerId);
            if (booking.archivedAt() != null) {
                shard.update("UPDATE booking SET provider_archived_at = NULL WHERE booking_id = ?", bookingId);
            }
            return new ArchiveChange(bookingId, booking.status(), booking.version(), null);
        });
    }

    /** A cancel or a second Archive at the same time waits here, then sees what the first one did. */
    private static Current lockOwn(JdbcTemplate shard, UUID bookingId, UUID providerId) {
        Current booking = shard.query("""
                SELECT provider_id, status, version, provider_archived_at FROM booking WHERE booking_id = ? FOR UPDATE
                """, (row, index) -> new Current(row.getObject("provider_id", UUID.class), row.getString("status"),
                row.getInt("version"), row.getObject("provider_archived_at", OffsetDateTime.class)), bookingId)
                .stream().findFirst().orElseThrow(OverviewRefused::notFound);
        if (!booking.providerId().equals(providerId)) {
            throw OverviewRefused.notFound(); // first, so the 409 says nothing about someone else's booking
        }
        return booking;
    }

    private ShardId shardOf(UUID bookingId) {
        try {
            return router.shardForBooking(bookingId);
        } catch (UnknownBookingReferenceException unknown) {
            throw OverviewRefused.notFound();
        }
    }

    private static <T> T inTransaction(JdbcTemplate shard, Supplier<T> change) {
        var tx = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
        return tx.execute(status -> change.get());
    }
}
