package com.roomscanner.pp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.ReplyError;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class ReplyCorrelatorTest {

    private static final String REPLY_TYPE = "booking.create.response";
    private static final IntSupplier ATTEMPTS_SENT = () -> 1;

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final MessageEnvelope<Map<String, String>> request =
            MessageEnvelope.request("booking.create.request", Map.of("roomId", "r-1"));

    @Test
    void successReplyCompletesTheRequestWithItsData() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);

        boolean settled = correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of("bookingId", "b-1"))));

        assertThat(settled).isTrue();
        assertThat(outcome).isCompleted();
        RequestOutcome.Success<JsonNode> success = (RequestOutcome.Success<JsonNode>) outcome.join();
        assertThat(success.data().get("bookingId").asText()).isEqualTo("b-1");
        assertThat(success.correlationId()).isEqualTo(request.correlationId());
        assertThat(success.attemptsSent()).isEqualTo(ATTEMPTS_SENT.getAsInt());
        assertThat(success.repliedAttempt()).isEqualTo(1);
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void errorReplyCompletesTheRequestAsErrorReply() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);

        correlator.onReply(replyJson(REPLY_TYPE, Reply.failed("ROOM_TAKEN", "Room is taken", false)));

        assertThat(outcome.join())
                .isEqualTo(new RequestOutcome.ErrorReply<>(request.correlationId(), 1, 1,
                        new ReplyError("ROOM_TAKEN", "Room is taken", false)));
    }

    @Test
    void replyOfAnotherTypeIsIgnoredAndTheRequestKeepsWaiting() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);

        boolean settled = correlator.onReply(replyJson("booking.cancel.response", Reply.ok(Map.of())));

        assertThat(settled).isFalse();
        assertThat(outcome).isNotDone();
        assertThat(correlator.outstandingRequests()).isOne();
    }

    @Test
    void replyWithBothDataAndErrorIsIgnored() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);
        Reply<Map<String, String>> both = new Reply<>(Map.of("a", "b"), new ReplyError("X", "x", false));

        assertThat(correlator.onReply(replyJson(REPLY_TYPE, both))).isFalse();
        assertThat(outcome).isNotDone();
    }

    @Test
    void replyWithNeitherDataNorErrorIsIgnored() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);

        assertThat(correlator.onReply(replyJson(REPLY_TYPE, new Reply<>(null, null)))).isFalse();
        assertThat(outcome).isNotDone();
    }

    @Test
    void malformedJsonIsIgnored() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);

        assertThat(correlator.onReply("{not an envelope")).isFalse();
        assertThat(outcome).isNotDone();
    }

    @Test
    void secondReplyIsIgnored() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);
        correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of("bookingId", "first"))));

        boolean settled = correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of("bookingId", "second"))));

        assertThat(settled).isFalse();
        assertThat(((RequestOutcome.Success<JsonNode>) outcome.join()).data().get("bookingId").asText()).isEqualTo("first");
    }

    @Test
    void replyForAnUnknownCorrelationIdIsIgnored() {
        assertThat(correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of())))).isFalse();
    }

    @Test
    void registeringTheSameCorrelationIdTwiceThrows() {
        correlator.register("c-1", REPLY_TYPE, ATTEMPTS_SENT);

        assertThatThrownBy(() -> correlator.register("c-1", REPLY_TYPE, ATTEMPTS_SENT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("c-1");
    }

    @Test
    void expireCompletesAPendingRequestAsUnknown() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register("c-1", REPLY_TYPE, () -> 4);

        boolean expired = correlator.expire("c-1");

        assertThat(expired).isTrue();
        assertThat(outcome.join()).isEqualTo(new RequestOutcome.Unknown<>("c-1", 4));
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void replyAfterExpiryIsIgnored() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);
        correlator.expire(request.correlationId());

        boolean settled = correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of())));

        assertThat(settled).isFalse();
        assertThat(outcome.join()).isInstanceOf(RequestOutcome.Unknown.class);
    }

    @Test
    void expireAfterAReplyKeepsTheReply() {
        CompletableFuture<RequestOutcome<JsonNode>> outcome = correlator.register(request.correlationId(), REPLY_TYPE, ATTEMPTS_SENT);
        correlator.onReply(replyJson(REPLY_TYPE, Reply.ok(Map.of())));

        assertThat(correlator.expire(request.correlationId())).isFalse();
        assertThat(outcome.join()).isInstanceOf(RequestOutcome.Success.class);
    }

    @Test
    void cancelAllSettlesEveryOutstandingRequestAsUnknown() {
        CompletableFuture<RequestOutcome<JsonNode>> first = correlator.register("c-1", REPLY_TYPE, ATTEMPTS_SENT);
        CompletableFuture<RequestOutcome<JsonNode>> second = correlator.register("c-2", REPLY_TYPE, ATTEMPTS_SENT);

        correlator.cancelAll();

        assertThat(first.join()).isEqualTo(new RequestOutcome.Unknown<>("c-1", 1));
        assertThat(second.join()).isEqualTo(new RequestOutcome.Unknown<>("c-2", 1));
        assertThat(correlator.outstandingRequests()).isZero();
    }

    private String replyJson(String type, Reply<?> reply) {
        return codec.encode(request.reply(type, reply));
    }
}
