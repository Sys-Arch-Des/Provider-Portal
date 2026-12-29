package com.roomscanner.pp.booking.order;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Answers PP-04, PP-06a and PP-06b on {@code rs.pp.booking.request}. Two attempts of one order may run at the same time;
 * {@link OrderService} decides once and gives both the same decision. {@link OrderLookup} and {@link BookingList} only
 * read.
 */
@Component
class OrderResponder {

    OrderResponder(RequestResponder responder, EnvelopeCodec codec, OrderService orders, OrderLookup lookup, BookingList list,
            @Qualifier("orderPool") ThreadPoolTaskExecutor orderPool) {
        responder.on(KafkaOperations.PP_04_CREATE_BOOKING, payload -> orders.handlePayload(codec, payload), orderPool);
        responder.on(KafkaOperations.PP_06A_LIST_BOOKINGS, list::handlePayload, orderPool);
        responder.on(KafkaOperations.PP_06B_LOOKUP_ORDER, lookup::handlePayload, orderPool);
    }
}
