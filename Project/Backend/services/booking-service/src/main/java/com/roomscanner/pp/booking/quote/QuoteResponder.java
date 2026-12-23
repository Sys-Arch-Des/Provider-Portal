package com.roomscanner.pp.booking.quote;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/** Answers PP-08 on {@code rs.pp.booking.request}. A resend is safe: {@link QuoteService} returns the stored quote. */
@Component
class QuoteResponder {

    QuoteResponder(RequestResponder responder, EnvelopeCodec codec, QuoteService quotes,
            @Qualifier("quotePool") ThreadPoolTaskExecutor quotePool) {
        responder.on(KafkaOperations.PP_08_QUOTE, payload -> quotes.handlePayload(codec, payload), quotePool);
    }
}
