package com.roomscanner.pp.booking.quote;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * Answers PP-08 and PP-10 on {@code rs.pp.booking.request}. A resend is safe: {@link QuoteService} returns the stored
 * quote and {@link HoldRelease} its state. PP-10 needs only the databases, so it runs with the orders and does not wait
 * behind quotes that wait for CP.
 */
@Component
class QuoteResponder {

    QuoteResponder(RequestResponder responder, EnvelopeCodec codec, QuoteService quotes, HoldRelease releases,
            @Qualifier("quotePool") ThreadPoolTaskExecutor quotePool,
            @Qualifier("orderPool") ThreadPoolTaskExecutor orderPool) {
        responder.on(KafkaOperations.PP_08_QUOTE, payload -> quotes.handlePayload(codec, payload), quotePool);
        responder.on(KafkaOperations.PP_10_RELEASE_QUOTE, releases::handlePayload, orderPool);
    }
}
