package com.roomscanner.pp.booking.order;

import java.util.List;

/**
 * One page of a customer's bookings, sent as PP-06a {@code data} (contract §4.8).
 *
 * @param nextCursor null on the last page
 */
record BookingListReply(List<BookingSummary> items, String nextCursor) {}
