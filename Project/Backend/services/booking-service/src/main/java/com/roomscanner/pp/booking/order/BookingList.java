package com.roomscanner.pp.booking.order;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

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
import org.springframework.dao.NonTransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * One customer's bookings, page by page (PP-06a, contract §4.8). They can be on every shard, because bookings are sharded
 * by branch, so each shard gives its next page and the first rows of all of them are the answer.
 */
@Component
class BookingList {
    private static final Logger log = LoggerFactory.getLogger(BookingList.class);

    /**
     * The same order as in the query. The ID is compared as text: PostgreSQL orders a {@code uuid} by its bytes, but
     * {@code UUID.compareTo} is signed, and a different order here would skip bookings.
     */
    private static final Comparator<BookingSummary> LIST_ORDER = Comparator
            .comparing(BookingSummary::checkIn, Comparator.reverseOrder())
            .thenComparing(BookingSummary::bookingId);

    private final BookingDatabases databases;

    BookingList(BookingDatabases databases) {
        this.databases = databases;
    }

    Reply<BookingListReply> handlePayload(JsonNode payload) {
        BookingListRequest request;
        try {
            request = BookingListRequest.from(payload);
        } catch (IllegalArgumentException invalid) {
            log.error("PP-06a message refused: {}", invalid.getMessage());
            return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid list request");
        }
        try {
            return Reply.ok(page(request));
        } catch (DataAccessException failure) {
            // Never a list without the bookings of a shard that is down. An error when asking again will not help.
            log.atLevel(failure instanceof NonTransientDataAccessException ? Level.ERROR : Level.WARN)
                    .log("PP-06a bookings not listed ({})", failure.getClass().getSimpleName());
            return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Booking list temporarily unavailable");
        }
    }

    private BookingListReply page(BookingListRequest request) {
        List<BookingSummary> found = new ArrayList<>();
        for (ShardId shard : databases.shardIds()) {
            found.addAll(next(databases.shard(shard), request));
        }
        found.sort(LIST_ORDER);
        if (found.size() <= request.limit()) {
            return new BookingListReply(found, null);
        }
        List<BookingSummary> items = List.copyOf(found.subList(0, request.limit()));
        return new BookingListReply(items, request.cursorAfter(items.getLast()));
    }

    /** One row more than the page, to know whether another page follows. */
    private static List<BookingSummary> next(JdbcTemplate shard, BookingListRequest request) {
        List<Object> values = new ArrayList<>(List.of(request.platformId(), request.customerId(),
                request.statuses().toArray(String[]::new)));
        String afterPosition = "";
        if (request.after() != null) {
            var after = request.after();
            afterPosition = "AND b.check_in <= ? AND (b.check_in < ? OR b.booking_id > ?)";
            values.addAll(List.of(after.checkIn(), after.checkIn(), after.bookingId()));
        }
        values.add(request.limit() + 1);
        return shard.query("SELECT b.*, " + BookingPayment.COLUMNS + """
                FROM booking b LEFT JOIN payment p ON p.booking_id = b.booking_id
                WHERE b.platform_code = ? AND b.customer_id = ? AND b.status = ANY (?) %s
                ORDER BY b.check_in DESC, b.booking_id
                LIMIT ?
                """.formatted(afterPosition), (row, index) -> BookingSummary.from(row), values.toArray());
    }
}
