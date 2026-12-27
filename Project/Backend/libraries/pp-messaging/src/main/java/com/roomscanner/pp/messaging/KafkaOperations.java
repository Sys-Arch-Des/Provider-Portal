package com.roomscanner.pp.messaging;

import java.util.List;
import java.util.Optional;

/**
 * The CP and PP Kafka operation index from contract v0.6 §3, identical to CP's {@code KafkaOperations}.
 * Services refer to these constants instead of repeating topic and type strings; change them only with the contract.
 */
public final class KafkaOperations {

    // CP to PP requests: PP answers.
    public static final KafkaOperation PP_01_SEARCH_PROVIDERS = new KafkaOperation("PP-01",
            Topics.SEARCH_REQUEST, "provider.search.request", Topics.SEARCH_RESPONSE, "provider.search.response");
    public static final KafkaOperation PP_02_LIST_ROOMS = new KafkaOperation("PP-02",
            Topics.ROOMS_REQUEST, "room.list.request", Topics.ROOMS_RESPONSE, "room.list.response");
    public static final KafkaOperation PP_03_GET_ROOM = new KafkaOperation("PP-03",
            Topics.ROOMS_REQUEST, "room.get.request", Topics.ROOMS_RESPONSE, "room.get.response");
    public static final KafkaOperation PP_08_QUOTE = new KafkaOperation("PP-08",
            Topics.BOOKING_REQUEST, "booking.quote.request", Topics.BOOKING_RESPONSE, "booking.quote.response");
    public static final KafkaOperation PP_10_RELEASE_QUOTE = new KafkaOperation("PP-10",
            Topics.BOOKING_REQUEST, "booking.quote.release.request",
            Topics.BOOKING_RESPONSE, "booking.quote.release.response");
    public static final KafkaOperation PP_04_CREATE_BOOKING = new KafkaOperation("PP-04",
            Topics.BOOKING_REQUEST, "booking.create.request", Topics.BOOKING_RESPONSE, "booking.create.response");
    public static final KafkaOperation PP_05_CANCEL_BOOKING = new KafkaOperation("PP-05",
            Topics.BOOKING_REQUEST, "booking.cancel.request", Topics.BOOKING_RESPONSE, "booking.cancel.response");
    public static final KafkaOperation PP_06A_LIST_BOOKINGS = new KafkaOperation("PP-06a",
            Topics.BOOKING_REQUEST, "booking.list.request", Topics.BOOKING_RESPONSE, "booking.list.response");
    public static final KafkaOperation PP_06B_LOOKUP_ORDER = new KafkaOperation("PP-06b",
            Topics.BOOKING_REQUEST, "booking.lookup.request", Topics.BOOKING_RESPONSE, "booking.lookup.response");
    public static final KafkaOperation PP_07A_EVENT_SUGGESTIONS = new KafkaOperation("PP-07a",
            Topics.EVENT_FAVORITE_REQUEST, "event.suggestions.request",
            Topics.EVENT_FAVORITE_RESPONSE, "event.suggestions.response");

    // PP to CP requests: CP answers.
    public static final KafkaOperation CP_02_RATING_STATS = new KafkaOperation("CP-02",
            Topics.RATING_REQUEST, "rating.stats.request", Topics.RATING_RESPONSE, "rating.stats.response");
    public static final KafkaOperation CP_03_REVIEW_LIST = new KafkaOperation("CP-03",
            Topics.RATING_REQUEST, "review.list.request", Topics.RATING_RESPONSE, "review.list.response");
    public static final KafkaOperation CP_04_MEMBERSHIP = new KafkaOperation("CP-04",
            Topics.CUSTOMER_REQUEST, "membership.get.request", Topics.CUSTOMER_RESPONSE, "membership.get.response");
    public static final KafkaOperation PP_09_PAYMENT_OPERATION = new KafkaOperation("PP-09",
            Topics.PAYMENT_COMMAND_REQUEST, "payment.operation.request",
            Topics.PAYMENT_COMMAND_RESPONSE, "payment.operation.acknowledged");

    // One-way events: durable processing, no business reply.
    public static final KafkaEvent CP_01_BOOKING_OUTCOME = new KafkaEvent("CP-01",
            Topics.BOOKING_OUTCOME, "booking.outcome.changed");
    public static final KafkaEvent CP_05_PAYMENT_OPERATION_RESULT = new KafkaEvent("CP-05",
            Topics.PAYMENT_COMMAND_RESULT, "payment.operation.result");

    public static final List<KafkaOperation> REQUEST_REPLY = List.of(
            PP_01_SEARCH_PROVIDERS, PP_02_LIST_ROOMS, PP_03_GET_ROOM, PP_08_QUOTE, PP_10_RELEASE_QUOTE,
            PP_04_CREATE_BOOKING, PP_05_CANCEL_BOOKING, PP_06A_LIST_BOOKINGS, PP_06B_LOOKUP_ORDER,
            PP_07A_EVENT_SUGGESTIONS, CP_02_RATING_STATS, CP_03_REVIEW_LIST, CP_04_MEMBERSHIP,
            PP_09_PAYMENT_OPERATION);

    public static final List<KafkaEvent> EVENTS = List.of(CP_01_BOOKING_OUTCOME, CP_05_PAYMENT_OPERATION_RESULT);

    private KafkaOperations() {
    }

    public static Optional<KafkaOperation> byId(String id) {
        return REQUEST_REPLY.stream().filter(operation -> operation.id().equals(id)).findFirst();
    }

    /** Used by the responder to route an incoming request to its operation. */
    public static Optional<KafkaOperation> byRequestType(String requestType) {
        return REQUEST_REPLY.stream().filter(operation -> operation.requestType().equals(requestType)).findFirst();
    }
}
