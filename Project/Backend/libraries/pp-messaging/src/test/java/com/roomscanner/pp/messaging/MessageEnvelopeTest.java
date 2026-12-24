package com.roomscanner.pp.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    void eventsAlwaysCarryACorrelationIdAndNoAttempt() {
        MessageEnvelope<String> linked = MessageEnvelope.event("booking.outcome.changed", "corr-1", "payload");
        MessageEnvelope<String> unlinked = MessageEnvelope.event("booking.outcome.changed", "payload");

        assertThat(linked.correlationId()).isEqualTo("corr-1");
        assertThat(unlinked.correlationId()).isNotBlank();
        assertThat(linked.attempt()).isNull();
        assertThat(unlinked.attempt()).isNull();
    }

    @Test
    void requestUnderAKnownCorrelationIdStartsAtAttemptOne() {
        MessageEnvelope<String> request = MessageEnvelope.request("booking.quote.request", "corr-1", "payload");

        assertThat(request.correlationId()).isEqualTo("corr-1");
        assertThat(request.attempt()).isEqualTo(1);
    }

    @Test
    void resendOfAnEnvelopeWithoutAttemptCountsFromOne() {
        MessageEnvelope<String> event = MessageEnvelope.event("booking.outcome.changed", "corr-1", "payload");

        assertThat(event.resend().attempt()).isEqualTo(2);
    }

    @Test
    void okReplyRejectsNullData() {
        assertThatThrownBy(() -> Reply.ok(null)).isInstanceOf(NullPointerException.class);
    }
}
