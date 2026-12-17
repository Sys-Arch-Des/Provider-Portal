package com.roomscanner.pp.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.roomscanner.pp.common.error.ErrorCode;
import org.junit.jupiter.api.Test;

class MessageEnvelopeTest {

    @Test
    void resendKeepsCorrelationAndBumpsAttempt() {
        MessageEnvelope<String> first = MessageEnvelope.request("booking.quote.request", "payload");
        MessageEnvelope<String> second = first.resend();

        assertThat(second.correlationId()).isEqualTo(first.correlationId());
        assertThat(second.messageId()).isNotEqualTo(first.messageId());
        assertThat(second.attempt()).isEqualTo(2);
    }

    @Test
    void replyCopiesCorrelationAndAttempt() {
        MessageEnvelope<String> request = MessageEnvelope.request("room.get.request", "payload").resend();
        MessageEnvelope<Reply<Object>> reply =
                request.reply("room.get.response", Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "try later"));

        assertThat(reply.correlationId()).isEqualTo(request.correlationId());
        assertThat(reply.attempt()).isEqualTo(2);
        assertThat(reply.payload().error().retryable()).isTrue();
    }

    @Test
    void eventsHaveNoCorrelationOrAttempt() {
        MessageEnvelope<String> event = MessageEnvelope.event("booking.outcome.changed", "payload");

        assertThat(event.correlationId()).isNull();
        assertThat(event.attempt()).isNull();
    }
}
