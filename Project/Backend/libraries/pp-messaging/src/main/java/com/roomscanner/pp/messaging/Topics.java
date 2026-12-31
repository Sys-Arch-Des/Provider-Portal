package com.roomscanner.pp.messaging;

/**
 * Kafka topic names. {@code rs.*} topics are shared with CP (PP API contract v0.6 §2): PP provisions {@code rs.pp.*},
 * CP provisions {@code rs.cp.*}. {@code pp.*} topics are internal to PP.
 */
public final class Topics {

    private Topics() {
    }

    // Search (PP-01, PP-02, PP-03)
    public static final String SEARCH_REQUEST = "rs.pp.search.request";
    public static final String SEARCH_RESPONSE = "rs.pp.search.response";
    public static final String ROOMS_REQUEST = "rs.pp.rooms.request";
    public static final String ROOMS_RESPONSE = "rs.pp.rooms.response";

    // Booking (PP-04, PP-05, PP-06a/b, PP-08, PP-10, CP-01)
    public static final String BOOKING_REQUEST = "rs.pp.booking.request";
    public static final String BOOKING_RESPONSE = "rs.pp.booking.response";
    public static final String BOOKING_OUTCOME = "rs.pp.booking.outcome";

    // Payments (PP-09, CP-05)
    public static final String PAYMENT_COMMAND_REQUEST = "rs.cp.payment.command.request";
    public static final String PAYMENT_COMMAND_RESPONSE = "rs.pp.payment.command.response";
    public static final String PAYMENT_COMMAND_RESULT = "rs.pp.payment.command.result";

    // Events (PP-07a)
    public static final String EVENT_FAVORITE_REQUEST = "rs.cp.event.favorite.request";
    public static final String EVENT_FAVORITE_RESPONSE = "rs.cp.event.favorite.response";

    // Ratings (CP-02, CP-03)
    public static final String RATING_REQUEST = "rs.cp.rating.request";
    public static final String RATING_RESPONSE = "rs.cp.rating.response";

    // Customer membership (CP-04)
    public static final String CUSTOMER_REQUEST = "rs.cp.customer.request";
    public static final String CUSTOMER_RESPONSE = "rs.cp.customer.response";

    // Internal PP events
    public static final String ROOM_EVENTS = "pp.room.events";
    public static final String RATING_EVENTS = "pp.rating.events";
    public static final String PROFILE_EVENTS = "pp.profile.events";
}
