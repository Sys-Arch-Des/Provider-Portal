package com.roomscanner.pp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RequestResponderTest {

    private static final KafkaOperation OPERATION = KafkaOperations.PP_02_LIST_ROOMS;

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private final RequestResponder responder = new RequestResponder((topic, key, json) -> {
        sent.add(new Sent(topic, key, codec.decode(json)));
        return CompletableFuture.completedFuture(null);
    }, codec);

    private record Sent(String topic, String key, MessageEnvelope<JsonNode> envelope) {
    }

    private String request(String type, int attempt) {
        MessageEnvelope<Object> first = MessageEnvelope.request(type, "corr-1", Map.of("providerId", "p-1"));
        MessageEnvelope<Object> envelope = attempt == 1 ? first : first.resend();
        return codec.encode(envelope);
    }

    @Test
    void repliesOnTheReplyTopicEchoingKeyCorrelationIdAndAttempt() {
        responder.on(OPERATION, payload -> Reply.ok(Map.of("echo", payload.get("providerId").asText())));

        responder.onRecord("provider-1", request(OPERATION.requestType(), 2)).join();

        assertThat(sent).hasSize(1);
        Sent reply = sent.get(0);
        assertThat(reply.topic()).isEqualTo(OPERATION.replyTopic());
        assertThat(reply.key()).isEqualTo("provider-1");
        assertThat(reply.envelope().type()).isEqualTo(OPERATION.replyType());
        assertThat(reply.envelope().correlationId()).isEqualTo("corr-1");
        assertThat(reply.envelope().attempt()).isEqualTo(2);
        assertThat(reply.envelope().payload().at("/data/echo").asText()).isEqualTo("p-1");
        assertThat(reply.envelope().payload().has("error")).isFalse();
    }

    @Test
    void anEnvelopeHandlerSeesTheSameCorrelationIdOnAResendAndANewMessageId() {
        List<MessageEnvelope<JsonNode>> received = new CopyOnWriteArrayList<>();
        responder.onEnvelope(OPERATION, request -> {
            received.add(request);
            return Reply.ok(Map.of("echo", request.payload().get("providerId").asText()));
        });

        responder.onRecord("k", request(OPERATION.requestType(), 1)).join();
        responder.onRecord("k", request(OPERATION.requestType(), 2)).join();

        assertThat(received).extracting(MessageEnvelope::correlationId).containsExactly("corr-1", "corr-1");
        assertThat(received).extracting(MessageEnvelope::attempt).containsExactly(1, 2);
        assertThat(received).extracting(MessageEnvelope::messageId).doesNotHaveDuplicates();
        assertThat(sent).hasSize(2).allSatisfy(reply -> {
            assertThat(reply.topic()).isEqualTo(OPERATION.replyTopic());
            assertThat(reply.envelope().correlationId()).isEqualTo("corr-1");
            assertThat(reply.envelope().payload().at("/data/echo").asText()).isEqualTo("p-1");
        });
    }

    @Test
    void anEnvelopeHandlerRunsOnItsExecutor() {
        List<Runnable> waiting = new CopyOnWriteArrayList<>();
        responder.onEnvelope(OPERATION, request -> Reply.ok(Map.of()), waiting::add);

        CompletableFuture<Void> answered = responder.onRecord("k", request(OPERATION.requestType(), 1));
        assertThat(sent).isEmpty();

        waiting.get(0).run();
        answered.join();
        assertThat(sent).hasSize(1);
    }

    @Test
    void oneRequestTypeCannotHaveAPayloadHandlerAndAnEnvelopeHandler() {
        responder.on(OPERATION, payload -> Reply.ok(Map.of()));

        assertThatThrownBy(() -> responder.onEnvelope(OPERATION, request -> Reply.ok(Map.of())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(OPERATION.requestType());
    }

    @Test
    void anErrorReplyKeepsItsCodeAndRetryableFlag() {
        responder.on(OPERATION, payload -> Reply.failed("FORBIDDEN", "not your branch", false));

        responder.onRecord("k", request(OPERATION.requestType(), 1)).join();

        JsonNode payload = sent.get(0).envelope().payload();
        assertThat(payload.at("/error/code").asText()).isEqualTo("FORBIDDEN");
        assertThat(payload.at("/error/retryable").asBoolean()).isFalse();
        assertThat(payload.has("data")).isFalse();
    }

    @Test
    void aHandlerThatThrowsGivesARetryableTemporarilyUnavailableReply() {
        responder.on(OPERATION, payload -> {
            throw new IllegalStateException("database down");
        });

        responder.onRecord("k", request(OPERATION.requestType(), 1)).join();

        JsonNode payload = sent.get(0).envelope().payload();
        assertThat(payload.at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(payload.at("/error/retryable").asBoolean()).isTrue();
        assertThat(payload.toString()).doesNotContain("database down");
    }

    /** Jackson fails on this getter, like data that cannot be serialised. */
    public static class Unserialisable {
        public String getValue() {
            throw new IllegalStateException("cannot be written");
        }
    }

    @Test
    void aReplyThatCannotBeEncodedBecomesARetryableErrorAndTheHandlerRunsOnce() {
        AtomicInteger runs = new AtomicInteger();
        responder.on(OPERATION, payload -> {
            runs.incrementAndGet();
            return Reply.ok(new Unserialisable());
        });

        responder.onRecord("k", request(OPERATION.requestType(), 1)).join();

        assertThat(runs).hasValue(1);
        JsonNode payload = sent.get(0).envelope().payload();
        assertThat(payload.at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(payload.at("/error/retryable").asBoolean()).isTrue();
    }

    @Test
    void aSlowHandlerLetsTheListenerGoOnAndAFullExecutorIsAnsweredAtOnce() {
        KafkaOperation slow = KafkaOperations.PP_01_SEARCH_PROVIDERS;
        CountDownLatch release = new CountDownLatch(1);
        try (var oneThread = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>())) {
            responder.on(slow, payload -> {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return Reply.ok("slow");
            }, oneThread);
            responder.on(OPERATION, payload -> Reply.ok("quick"));
            try {
                var running = responder.onRecord("k1", request(slow.requestType(), 1));
                responder.onRecord("k2", request(slow.requestType(), 1)).join();
                responder.onRecord("k3", request(OPERATION.requestType(), 1)).join();

                assertThat(running).isNotDone();
                assertThat(sent).extracting(Sent::key).containsExactly("k2", "k3");
                JsonNode refused = sent.get(0).envelope().payload();
                assertThat(sent.get(0).topic()).isEqualTo(slow.replyTopic());
                assertThat(refused.at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
                assertThat(refused.at("/error/retryable").asBoolean()).isTrue();

                release.countDown();
                running.join();
            } finally {
                release.countDown(); // a failed assertion must not leave the executor waiting
            }
        }
        assertThat(sent.get(2).key()).isEqualTo("k1");
        assertThat(sent.get(2).envelope().payload().at("/data").asText()).isEqualTo("slow");
    }

    @Test
    void aHandlerWithoutAnExecutorRunsOnTheListenerThread() {
        List<Thread> ranOn = new CopyOnWriteArrayList<>();
        responder.on(OPERATION, payload -> {
            ranOn.add(Thread.currentThread());
            return Reply.ok("x");
        });

        responder.onRecord("k", request(OPERATION.requestType(), 1));

        assertThat(ranOn).containsExactly(Thread.currentThread());
    }

    @Test
    void aReplyThatCannotBeSentIsAFailedFutureAndNeverThrown() {
        var brokerDown = new RequestResponder((topic, key, json) -> {
            throw new IllegalStateException("broker down");
        }, codec);
        KafkaOperation refused = KafkaOperations.PP_01_SEARCH_PROVIDERS;
        brokerDown.on(OPERATION, payload -> Reply.ok("x"));
        brokerDown.on(refused, payload -> Reply.ok("x"), task -> {
            throw new RejectedExecutionException();
        });

        assertThat(brokerDown.onRecord("k", request(OPERATION.requestType(), 1))).isCompletedExceptionally();
        assertThat(brokerDown.onRecord("k", request(refused.requestType(), 1))).isCompletedExceptionally();
    }

    @Test
    void aTypeWithoutAHandlerIsDroppedWithoutAReply() {
        responder.on(OPERATION, payload -> Reply.ok("x"));

        responder.onRecord("k", request("provider.unknown.request", 1)).join();

        assertThat(sent).isEmpty();
    }

    @Test
    void textThatIsNotAnEnvelopeIsDroppedWithoutAReply() {
        responder.on(OPERATION, payload -> Reply.ok("x"));

        responder.onRecord("k", "not json").join();
        responder.onRecord("k", "{\"type\":\"x\"}").join();

        assertThat(sent).isEmpty();
    }

    @Test
    void theSameTypeCannotBeRegisteredTwice() {
        responder.on(OPERATION, payload -> Reply.ok("x"));

        assertThatThrownBy(() -> responder.on(OPERATION, payload -> Reply.ok("y")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void listensOnTheRequestTopicsOfItsHandlers() {
        responder.on(OPERATION, payload -> Reply.ok("x"));

        assertThat(responder.requestTopics()).containsExactly(OPERATION.requestTopic());
    }
}
