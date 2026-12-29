package com.roomscanner.pp.booking.order;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * What CP asks with PP-06a (contract §4.8).
 *
 * @param statuses never empty: a request without a filter has every status
 * @param after    where the page before ended, null for the first page
 */
record BookingListRequest(String platformId, String customerId, Set<String> statuses, Position after, int limit) {

    private static final Set<String> ALL_STATUSES =
            Set.of("PENDING", "APPROVED", "CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER", "COMPLETED");
    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 50;

    /** The two values the list is ordered by. The next page starts right after them. */
    record Position(LocalDate checkIn, UUID bookingId) {}

    /** @throws IllegalArgumentException if a field breaks the contract (maps to VALIDATION_ERROR) */
    static BookingListRequest from(JsonNode payload) {
        String platform = OrderLookup.id(payload, "platformId", 64);
        String customer = OrderLookup.id(payload, "customerId", 128);
        Set<String> statuses = statuses(payload.path("statuses"));
        JsonNode cursor = payload.path("cursor");
        return new BookingListRequest(platform, customer, statuses,
                isAbsent(cursor) ? null : position(cursor.asText(), fingerprint(platform, customer, statuses)),
                limit(payload.path("limit")));
    }

    /** The opaque cursor of the contract: the position, and the filters it belongs to. */
    String cursorAfter(BookingSummary last) {
        String text = String.join(" ", fingerprint(platformId, customerId, statuses), last.checkIn().toString(),
                last.bookingId());
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Position position(String cursor, String fingerprint) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(" ");
            // The year has four digits, because PostgreSQL refuses dates that Java still reads.
            if (parts.length == 3 && parts[0].equals(fingerprint) && parts[1].matches("\\d{4}-\\d\\d-\\d\\d")) {
                return new Position(LocalDate.parse(parts[1]), UUID.fromString(parts[2]));
            }
        } catch (IllegalArgumentException | DateTimeException notACursor) {
            // the same answer as below
        }
        throw new IllegalArgumentException("The cursor does not belong to this list");
    }

    private static String fingerprint(String platform, String customer, Set<String> statuses) {
        String text = List.of(platform, customer, new TreeSet<>(statuses)).toString();
        return UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** An empty list is no filter, as in PP-01. */
    private static Set<String> statuses(JsonNode filter) {
        if (isAbsent(filter)) {
            return ALL_STATUSES;
        }
        var statuses = new TreeSet<String>();
        filter.forEach(status -> statuses.add(status.asText()));
        if (!filter.isArray() || !ALL_STATUSES.containsAll(statuses)) {
            throw new IllegalArgumentException("Invalid field statuses");
        }
        return statuses.isEmpty() ? ALL_STATUSES : statuses;
    }

    private static int limit(JsonNode limit) {
        if (isAbsent(limit)) {
            return DEFAULT_LIMIT;
        }
        if (!limit.isInt() || limit.intValue() < 1 || limit.intValue() > MAX_LIMIT) {
            throw new IllegalArgumentException("Invalid field limit");
        }
        return limit.intValue();
    }

    private static boolean isAbsent(JsonNode value) {
        return value.isMissingNode() || value.isNull();
    }
}
