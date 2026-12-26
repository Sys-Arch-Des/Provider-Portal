package com.roomscanner.pp.booking.reservation;

import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/** Answers PP-05 on {@code rs.pp.booking.request}. It needs only the databases, so it runs with the orders. */
@Component
class CancellationResponder {

    CancellationResponder(RequestResponder responder, CustomerCancellation cancellations,
            @Qualifier("orderPool") ThreadPoolTaskExecutor orderPool) {
        responder.on(KafkaOperations.PP_05_CANCEL_BOOKING, cancellations::handlePayload, orderPool);
    }
}
