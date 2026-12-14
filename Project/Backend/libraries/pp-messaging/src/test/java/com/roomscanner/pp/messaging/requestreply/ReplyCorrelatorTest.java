package com.roomscanner.pp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class ReplyCorrelatorTest {

    private static final String REPLY_TYPE = "booking.create.response";

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final MessageEnvelope<Map<String, String>> request =
            MessageEnvelope.request("booking.create.request", Map.of("roomId", "r-1"));

    @Test
    void successReplyCompletesTheRequestWithItsData() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);

        boolean settled = correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of("bookingId", "b-1"))));

        assertThat(settled).isTrue();
        assertThat(outcome).isCompleted();
        RequestOutcome.Success success = (RequestOutcome.Success) outcome.join();
        assertThat(success.data().get("bookingId").asText()).isEqualTo("b-1");
        assertThat(success.repliedAttempt()).isEqualTo(1);
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void errorReplyCompletesTheRequestAsErrorReply() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);

        correlator.onReply(replyJson(REPLY_TYPE, Reply.failed("ROOM_TAKEN", "Room is taken", false)));

        assertThat(outcome.join())
                .isEqualTo(new RequestOutcome.ErrorReply("ROOM_TAKEN", "Room is taken", false, 1));
    }

    @Test
    void replyOfAnotherTypeIsIgnoredAndTheRequestKeepsWaiting() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);

        boolean settled = correlator.onReply(replyJson("booking.cancel.response", Reply.ok(Map.of())));

        assertThat(settled).isFalse();
        assertThat(outcome).isNotDone();
        assertThat(correlator.outstandingRequests()).isOne();
    }

    @Test
    void replyWithBothDataAndErrorIsIgnored() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);
        Reply<Map<String, String>> both = new Reply<>(Map.of("a", "b"), new Reply.MessageError("X", "x", false));

        assertThat(correlator.onReply(replyJson(REPLY_TYPE, both))).isFalse();
        assertThat(outcome).isNotDone();
    }

    @Test
    void replyWithNeitherDataNorErrorIsIgnored() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);

        assertThat(correlator.onReply(replyJson(REPLY_TYPE, new Reply<>(null, null)))).isFalse();
        assertThat(outcome).isNotDone();
    }

    @Test
    void malformedJsonIsIgnored() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);

        assertThat(correlator.onReply("{not an envelope")).isFalse();
        assertThat(outcome).isNotDone();
    }

    @Test
    void secondReplyIsIgnored() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);
        correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of("bookingId", "first"))));

        boolean settled = correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of("bookingId", "second"))));

        assertThat(settled).isFalse();
        assertThat(((RequestOutcome.Success) outcome.join()).data().get("bookingId").asText()).isEqualTo("first");
    }

    @Test
    void replyForAnUnknownCorrelationIdIsIgnored() {
        assertThat(correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of())))).isFalse();
    }

    @Test
    void registeringTheSameCorrelationIdTwiceThrows() {
        correlator.register("c-1", REPLY_TYPE);

        assertThatThrownBy(() -> correlator.register("c-1", REPLY_TYPE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("c-1");
    }

    @Test
    void expireCompletesAPendingRequestAsUnknown() {
        CompletableFuture<RequestOutcome> outcome = correlator.register("c-1", REPLY_TYPE);

        boolean expired = correlator.expire("c-1", 4);

        assertThat(expired).isTrue();
        assertThat(outcome.join()).isEqualTo(new RequestOutcome.Unknown(4));
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void replyAfterExpiryIsIgnored() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);
        correlator.expire(request.correlationId(), 4);

        boolean settled = correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of())));

        assertThat(settled).isFalse();
        assertThat(outcome.join()).isInstanceOf(RequestOutcome.Unknown.class);
    }

    @Test
    void expireAfterAReplyKeepsTheReply() {
        CompletableFuture<RequestOutcome> outcome = correlator.register(request.correlationId(), REPLY_TYPE);
        correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of())));

        assertThat(correlator.expire(request.correlationId(), 4)).isFalse();
        assertThat(outcome.join()).isInstanceOf(RequestOutcome.Success.class);
    }

    @Test
    void cancelAllSettlesEveryOutstandingRequestAsUnknown() {
        CompletableFuture<RequestOutcome> first = correlator.register("c-1", REPLY_TYPE);
        CompletableFuture<RequestOutcome> second = correlator.register("c-2", REPLY_TYPE);

        correlator.cancelAll(2);

        assertThat(first.join()).isEqualTo(new RequestOutcome.Unknown(2));
        assertThat(second.join()).isEqualTo(new RequestOutcome.Unknown(2));
        assertThat(correlator.outstandingRequests()).isZero();
    }

    private String replyJson(String type, Reply<?> reply) {
        return codec.encode(request.reply(type, reply));
    }
}
