package com.roomscanner.pp.booking.overview;

import static com.roomscanner.pp.booking.overview.ProviderBookingViews.moment;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import com.roomscanner.pp.booking.overview.ProviderBookingViews.BookingDetail;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.BookingListItem;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.Money;
import com.roomscanner.pp.booking.overview.ProviderBookingViews.MoneyReturn;
import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.booking.shard.ShardId;
import com.roomscanner.pp.booking.shard.ShardRouter;
import com.roomscanner.pp.booking.shard.UnknownBookingReferenceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

/** Reads the provider's bookings for the Bookings pages. Nothing here changes a booking. */
@Service
class ProviderBookingQuery {

    /** The list's columns, also the start of the detail's. The payment's time is when the request arrived. */
    private static final String SUMMARY_COLUMNS = """
            b.booking_id, b.order_id, b.provider_id, b.branch_id, b.room_id, b.room_name, b.check_in, b.check_out,
            b.quantity, b.adults, b.children, b.version, b.status, b.total_amount, b.currency, b.property_timezone,
            b.customer_name, b.provider_archived_at, coalesce(p.paid_at, b.created_at) AS received_at
            """;

    /** New requests first, then by arrival, the newest first. Equal times by booking ID, so the order never jumps. */
    private static final Comparator<Found> LIST_ORDER = Comparator
            .comparing((Found found) -> !found.item().bookingStatus().equals("PENDING"))
            .thenComparing(Found::receivedAt, Comparator.reverseOrder())
            .thenComparing(found -> found.item().bookingId());

    private record Found(Instant receivedAt, BookingListItem item) {}

    private static final RowMapper<Found> LIST_ROW = (row, index) -> {
        OffsetDateTime received = row.getObject("received_at", OffsetDateTime.class);
        return new Found(received.toInstant(), new BookingListItem(row.getObject("booking_id", UUID.class),
                row.getString("order_id"), row.getObject("provider_id", UUID.class), null,
                row.getObject("branch_id", UUID.class), null, row.getObject("room_id", UUID.class),
                row.getString("room_name"), date(row.getObject("check_in", LocalDate.class)),
                date(row.getObject("check_out", LocalDate.class)), row.getInt("quantity"), row.getInt("adults"),
                row.getInt("children"), row.getInt("version"), row.getString("status"),
                new Money(row.getLong("total_amount"), row.getString("currency")), row.getString("property_timezone"),
                row.getString("customer_name"), moment(received),
                moment(row.getObject("provider_archived_at", OffsetDateTime.class))));
    };

    private final BookingDatabases databases;
    private final ShardRouter router;

    ProviderBookingQuery(BookingDatabases databases, ShardRouter router) {
        this.databases = databases;
        this.router = router;
    }

    /**
     * Every booking of the provider, on every shard: a provider's branches can be on different shards. All statuses and
     * archived ones too; the web app makes the tabs.
     *
     * @throws org.springframework.dao.DataAccessException if a shard does not answer. Never a list without its bookings.
     */
    List<BookingListItem> list(UUID providerId) {
        List<Found> found = new ArrayList<>();
        for (ShardId shard : databases.shardIds()) {
            found.addAll(databases.shard(shard).query("SELECT " + SUMMARY_COLUMNS + """
                    FROM booking b LEFT JOIN payment p USING (booking_id)
                    WHERE b.provider_id = ?
                    """, LIST_ROW, providerId));
        }
        return found.stream().sorted(LIST_ORDER).map(Found::item).toList();
    }

    /** @throws OverviewRefused 404 if there is no such booking or it belongs to another provider */
    BookingDetail detail(UUID providerId, UUID bookingId) {
        JdbcTemplate shard = databases.shard(shardOf(bookingId));
        BookingDetail detail = shard.query("SELECT " + SUMMARY_COLUMNS + """
                , b.membership, q.subtotal_amount, q.currency AS quote_currency, q.discount_percent, b.approved_at,
                  b.review_eligible_from, b.cancelled_at, b.cancellation_reason
                FROM booking b JOIN booking_quote q ON q.quote_id = b.quote_id
                LEFT JOIN payment p USING (booking_id)
                WHERE b.booking_id = ?
                """, (row, index) -> {
            BookingListItem item = LIST_ROW.mapRow(row, index).item();
            return new BookingDetail(item.bookingId(), item.orderId(), item.providerId(), item.providerName(),
                    item.branchId(), item.branchAddress(), item.roomId(), item.roomName(), item.checkIn(),
                    item.checkOut(), item.quantity(), item.adults(), item.children(), item.reservationVersion(),
                    item.bookingStatus(), item.totalAmount(), item.propertyTimeZone(), item.customerName(),
                    item.receivedAt(), item.archivedAt(), row.getString("membership"),
                    new Money(row.getLong("subtotal_amount"), row.getString("quote_currency")),
                    row.getBigDecimal("discount_percent"), moment(row.getObject("approved_at", OffsetDateTime.class)),
                    moment(row.getObject("review_eligible_from", OffsetDateTime.class)),
                    moment(row.getObject("cancelled_at", OffsetDateTime.class)), row.getString("cancellation_reason"),
                    null);
        }, bookingId).stream().findFirst().orElseThrow(OverviewRefused::notFound);
        if (!detail.providerId().equals(providerId)) {
            throw OverviewRefused.notFound(); // the same answer as an unknown booking
        }
        return withMoneyReturn(detail, moneyReturn(shard, bookingId));
    }

    /**
     * The newest request to give the money back after a cancellation (PP-09 with a cancellation reason). Approving asks
     * for other operations (release, payout); they are not a return.
     */
    private static MoneyReturn moneyReturn(JdbcTemplate shard, UUID bookingId) {
        return shard.query("""
                SELECT o.status, o.gateway_reference, o.failure_code, o.updated_at
                FROM payment_operation o JOIN payment p USING (payment_id)
                WHERE p.booking_id = ? AND o.reason_code IN ('CUSTOMER_CANCELLED', 'PROVIDER_CANCELLED')
                ORDER BY o.created_at DESC, o.operation_id DESC LIMIT 1
                """, (row, index) -> new MoneyReturn(row.getString("status"), row.getString("gateway_reference"),
                row.getString("failure_code"), moment(row.getObject("updated_at", OffsetDateTime.class))), bookingId)
                .stream().findFirst().orElse(null);
    }

    private static BookingDetail withMoneyReturn(BookingDetail d, MoneyReturn moneyReturn) {
        return new BookingDetail(d.bookingId(), d.orderId(), d.providerId(), d.providerName(), d.branchId(),
                d.branchAddress(), d.roomId(), d.roomName(), d.checkIn(), d.checkOut(), d.quantity(), d.adults(),
                d.children(), d.reservationVersion(), d.bookingStatus(), d.totalAmount(), d.propertyTimeZone(),
                d.customerName(), d.receivedAt(), d.archivedAt(), d.membership(), d.subtotalAmount(),
                d.discountPercent(), d.approvedAt(), d.reviewEligibleFrom(), d.cancelledAt(), d.cancellationReason(),
                moneyReturn);
    }

    private ShardId shardOf(UUID bookingId) {
        try {
            return router.shardForBooking(bookingId);
        } catch (UnknownBookingReferenceException unknown) {
            throw OverviewRefused.notFound();
        }
    }

    private static String date(LocalDate value) {
        return value.toString();
    }
}
