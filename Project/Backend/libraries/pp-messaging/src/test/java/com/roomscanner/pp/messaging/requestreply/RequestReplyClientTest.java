package com.roomscanner.pp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RequestReplyClientTest {

    private static final KafkaOperation OPERATION = KafkaOperations.PP_04_CREATE_BOOKING;
    private static final String KEY = "order-1";
    private static final Duration WAIT = Duration.ofSeconds(5);

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final RecordingSender sender = new RecordingSender();
    private final RequestReplyClient client = new RequestReplyClient(sender, correlator, codec,
            new RetryPolicy(3, Duration.ofMillis(100)));

    @AfterEach
    void closeClient() {
        client.close();
    }

    @Test
    void replyToTheFirstAttemptSucceedsWithoutResend() {
        CompletableFuture<RequestOutcome> outcome = client.send(OPERATION, KEY, Map.of("a", 1));

        reply(sender.awaitSends(1).get(0), Reply.ok(Map.of("orderId", "o-1")));

        RequestOutcome.Success success = (RequestOutcome.Success) await(outcome);
        assertThat(success.repliedAttempt()).isEqualTo(1);
        assertThat(success.data().get("orderId").asText()).isEqualTo("o-1");
        assertThat(sender.sent()).hasSize(1);
        assertThat(sender.sent().get(0).topic()).isEqualTo(OPERATION.requestTopic());
        assertThat(sender.sent().get(0).key()).isEqualTo(KEY);
    }

    @Test
    void resendsWithSameCorrelationIdKeyAndNewMessageIdThenSucceedsOnReplyToAttemptTwo() {
        CompletableFuture<RequestOutcome> outcome = client.send(OPERATION, KEY, Map.of("a", 1));

        List<Sent> sends = sender.awaitSends(2);
        reply(sends.get(1), Reply.ok(Map.of("orderId", "o-1")));

        assertThat(((RequestOutcome.Success) await(outcome)).repliedAttempt()).isEqualTo(2);
        MessageEnvelope<JsonNode> first = decode(sends.get(0));
        MessageEnvelope<JsonNode> second = decode(sends.get(1));
        assertThat(second.correlationId()).isEqualTo(first.correlationId());
        assertThat(second.messageId()).isNotEqualTo(first.messageId());
        assertThat(second.payload()).isEqualTo(first.payload());
        assertThat(sends).extracting(Sent::key).containsExactly(KEY, KEY);
        assertThat(List.of(first.attempt(), second.attempt())).containsExactly(1, 2);
    }

    @Test
    void noReplyToAnyAttemptEndsAsUnknownAfterFourSends() {
        CompletableFuture<RequestOutcome> outcome = client.send(OPERATION, KEY, Map.of("a", 1));

        assertThat(await(outcome)).isEqualTo(new RequestOutcome.Unknown(4));
        assertThat(sender.sent()).hasSize(4);
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void errorReplyIsADefinitiveAnswerAndStopsResending() {
        CompletableFuture<RequestOutcome> outcome = client.send(OPERATION, KEY, Map.of("a", 1));

        reply(sender.awaitSends(1).get(0), Reply.failed("ROOM_TAKEN", "Room is taken", false));

        assertThat(await(outcome))
                .isEqualTo(new RequestOutcome.ErrorReply("ROOM_TAKEN", "Room is taken", false, 1));
    }

    @Test
    void closeSettlesPendingRequestsAsUnknownAndRefusesNewOnes() {
        RequestReplyClient slow = new RequestReplyClient(sender, correlator, codec,
                new RetryPolicy(3, Duration.ofSeconds(30)));
        CompletableFuture<RequestOutcome> outcome = slow.send(OPERATION, KEY, Map.of("a", 1));
        sender.awaitSends(1);

        slow.close();

        assertThat(await(outcome)).isEqualTo(new RequestOutcome.Unknown(1));
        assertThatThrownBy(() -> slow.send(OPERATION, KEY, Map.of("a", 1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void failedSendCountsAsAnAttemptAndEndsAsUnknownNotAsException() {
        sender.failEverySend = true;

        CompletableFuture<RequestOutcome> outcome = client.send(OPERATION, KEY, Map.of("a", 1));

        assertThat(await(outcome)).isEqualTo(new RequestOutcome.Unknown(4));
        assertThat(sender.sent()).hasSize(4);
    }

    @Test
    void senderThrowingSynchronouslyIsHandledLikeAFailedSend() {
        sender.throwOnSend = true;

        assertThat(await(client.send(OPERATION, KEY, Map.of("a", 1)))).isEqualTo(new RequestOutcome.Unknown(4));
    }

    private void reply(Sent request, Reply<?> reply) {
        MessageEnvelope<JsonNode> sentRequest = decode(request);
        correlator.onReply(codec.encode(sentRequest.reply(OPERATION.replyType(), reply)));
    }

    private MessageEnvelope<JsonNode> decode(Sent sent) {
        return codec.decode(sent.json());
    }

    private static RequestOutcome await(CompletableFuture<RequestOutcome> outcome) {
        return outcome.orTimeout(WAIT.toMillis(), TimeUnit.MILLISECONDS).join();
    }

    private record Sent(String topic, String key, String json) {
    }

    private static final class RecordingSender implements EnvelopeSender {
        private final List<Sent> sent = new CopyOnWriteArrayList<>();
        private final BlockingQueue<Sent> arrivals = new LinkedBlockingQueue<>();
        volatile boolean failEverySend;
        volatile boolean throwOnSend;

        @Override
        public CompletableFuture<Void> send(String topic, String key, String json) {
            Sent message = new Sent(topic, key, json);
            sent.add(message);
            arrivals.add(message);
            if (throwOnSend) {
                throw new IllegalStateException("broker down");
            }
            return failEverySend ? CompletableFuture.failedFuture(new IllegalStateException("not acked"))
                    : CompletableFuture.completedFuture(null);
        }

        List<Sent> sent() {
            return List.copyOf(sent);
        }

        /** Waits on the arrival queue, not a sleep, until {@code count} sends were recorded. */
        List<Sent> awaitSends(int count) {
            try {
                for (int i = 0; i < count; i++) {
                    assertThat(arrivals.poll(WAIT.toMillis(), TimeUnit.MILLISECONDS))
                            .as("send number %d", i + 1).isNotNull();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            return sent().subList(0, count);
        }
    }
}
