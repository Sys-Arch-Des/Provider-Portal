package com.roomscanner.pp.rating.cp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.ReplyError;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.messaging.requestreply.ReplyCorrelator;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * M2-38b with a test responder instead of Kafka, as {@link RatingStatsClientTest} does for CP-02: the real
 * {@link RequestReplyClient} and {@link ReplyCorrelator}, a sender that records what PP publishes, and replies handed
 * straight to the correlator. {@link RatingStatsKafkaTest} also runs CP-03 over a real broker.
 */
class ReviewListClientTest {

    private static final String PLATFORM = "platform-14"; // CP's code (contract §2)

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final LinkedBlockingQueue<Sent> sent = new LinkedBlockingQueue<>();
    // One resend, 300 ms each, so the no-reply case ends quickly. D1's real values are pp-messaging's defaults.
    private final RequestReplyClient requests = new RequestReplyClient(
            (topic, key, json) -> {
                sent.add(new Sent(topic, key, json));
                return CompletableFuture.completedFuture(null);
            },
            correlator, codec, new RetryPolicy(1, Duration.ofMillis(300)));
    private final ReviewListClient client = new ReviewListClient(requests, PLATFORM);

    private final UUID provider = UUID.randomUUID();

    @AfterEach
    void close() {
        requests.close();
    }

    @Test
    void asksForTheFirstPageOfTheProviderOnTheRatingTopic() throws Exception {
        client.fetch(provider, null, 10);

        Sent request = nextSend();
        MessageEnvelope<JsonNode> envelope = codec.decode(request.json());
        assertThat(request.topic()).isEqualTo("rs.cp.rating.request");
        assertThat(request.key()).isEqualTo(provider.toString());
        assertThat(envelope.type()).isEqualTo("review.list.request");
        assertThat(envelope.attempt()).isEqualTo(1);
        assertThat(envelope.payload().get("platformId").asText()).isEqualTo(PLATFORM);
        assertThat(envelope.payload().get("providerId").asText()).isEqualTo(provider.toString());
        assertThat(envelope.payload().get("cursor").isNull()).isTrue();
        assertThat(envelope.payload().get("limit").asInt()).isEqualTo(10);
    }

    @Test
    void passesCpsCursorBackUnchangedForTheNextPage() throws Exception {
        client.fetch(provider, "opaque-cursor==", 20);

        JsonNode payload = codec.decode(nextSend().json()).payload();
        assertThat(payload.get("cursor").asText()).isEqualTo("opaque-cursor==");
        assertThat(payload.get("limit").asInt()).isEqualTo(20);
    }

    @Test
    void keepsTheApprovedFieldsAndCpsNextCursorAndDropsAnythingElse() throws Exception {
        CompletableFuture<ReviewListResult> result = client.fetch(provider, null, 10);

        replyWithData(nextSend(), """
                {"items": [
                   {"reviewId": "rev-1", "customerName": "Guest A", "overall": 5, "comment": "Easy check-in.",
                    "createdAt": "2026-11-18T09:00:00Z", "email": "guest@example.com", "customerId": "c-1"},
                   {"reviewId": "rev-2", "customerName": "Guest B", "overall": 3, "comment": null,
                    "createdAt": "2026-11-17T08:00:00Z"}],
                 "nextCursor": "page-2"}
                """);

        ReviewPage page = ((ReviewListResult.Found) await(result)).page();
        assertThat(page.nextCursor()).isEqualTo("page-2");
        assertThat(page.items()).containsExactly(
                new ReviewPage.Review("rev-1", "Guest A", 5, "Easy check-in.", Instant.parse("2026-11-18T09:00:00Z")),
                new ReviewPage.Review("rev-2", "Guest B", 3, null, Instant.parse("2026-11-17T08:00:00Z")));
    }

    @Test
    void anEmptyLastPageIsFoundNotUnavailable() throws Exception {
        CompletableFuture<ReviewListResult> result = client.fetch(provider, null, 10);

        replyWithData(nextSend(), """
                {"items": [], "nextCursor": null}
                """);

        ReviewPage page = ((ReviewListResult.Found) await(result)).page();
        assertThat(page.items()).isEmpty();
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void aReplyWithoutItemsOrWithAReviewWithoutAnIdIsNotUsed() throws Exception {
        CompletableFuture<ReviewListResult> noItems = client.fetch(provider, null, 10);
        replyWithData(nextSend(), """
                {"nextCursor": null}
                """);
        assertThat(await(noItems)).isInstanceOfSatisfying(ReviewListResult.Unavailable.class,
                unavailable -> assertThat(unavailable.reason()).contains("no items"));

        CompletableFuture<ReviewListResult> noId = client.fetch(provider, null, 10);
        replyWithData(nextSend(), """
                {"items": [{"customerName": "Guest A", "overall": 5}], "nextCursor": null}
                """);
        assertThat(await(noId)).isInstanceOfSatisfying(ReviewListResult.Unavailable.class,
                unavailable -> assertThat(unavailable.reason()).contains("reviewId"));
    }

    @Test
    void aReplyThatDoesNotFitTheSchemaIsUnavailableNotAnException() throws Exception {
        CompletableFuture<ReviewListResult> result = client.fetch(provider, null, 10);

        replyWithData(nextSend(), """
                {"items": [{"reviewId": "rev-1", "createdAt": "yesterday"}], "nextCursor": null}
                """);

        assertThat(await(result)).isInstanceOfSatisfying(ReviewListResult.Unavailable.class,
                unavailable -> assertThat(unavailable.attempts()).isOne());
    }

    @Test
    void aReplyThatDoesNotFitTheSchemaKeepsTheAttemptsSent() throws Exception {
        // M2-38c: the request log must show the real attempt, not 1, when the reply to the resend does not fit.
        CompletableFuture<ReviewListResult> result = client.fetch(provider, null, 10);
        nextSend();
        Sent resend = nextSend(); // no reply to the first attempt within the reply timeout

        replyWithData(resend, """
                {"items": [{"reviewId": "rev-1", "createdAt": "yesterday"}], "nextCursor": null}
                """);

        assertThat(codec.decode(resend.json()).attempt()).isEqualTo(2);
        assertThat(await(result)).isInstanceOfSatisfying(ReviewListResult.Unavailable.class,
                unavailable -> assertThat(unavailable.attempts()).isEqualTo(2));
    }

    @Test
    void aFinalErrorFromCpIsADefinitiveRefusal() throws Exception {
        CompletableFuture<ReviewListResult> result = client.fetch(provider, "stale", 10);
        Sent request = nextSend();

        correlator.onReply(codec.encode(codec.decode(request.json()).reply("review.list.response",
                Reply.failed(ErrorCode.VALIDATION_ERROR, "cursor is not valid"))));

        assertThat(await(result)).isInstanceOfSatisfying(ReviewListResult.Refused.class, refused ->
                assertThat(refused.error()).isEqualTo(new ReplyError("VALIDATION_ERROR", "cursor is not valid", false)));
    }

    @Test
    void aRetryableErrorFromCpIsUnavailableNotARefusal() throws Exception {
        CompletableFuture<ReviewListResult> result = client.fetch(provider, null, 10);
        Sent request = nextSend();

        correlator.onReply(codec.encode(codec.decode(request.json()).reply("review.list.response",
                Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Review shard is down"))));

        assertThat(await(result)).isInstanceOfSatisfying(ReviewListResult.Unavailable.class,
                unavailable -> assertThat(unavailable.code()).isEqualTo(ErrorCode.TEMPORARILY_UNAVAILABLE));
    }

    @Test
    void noReplyResendsTheSamePageRequestUnderTheSameCorrelationIdThenEndsAsTemporarilyUnavailable() throws Exception {
        UUID correlationId = UUID.randomUUID();

        ReviewListResult outcome = await(client.fetch(provider, "page-2", 10, correlationId));

        assertThat(outcome).isInstanceOfSatisfying(ReviewListResult.Unavailable.class, unavailable -> {
            assertThat(unavailable.correlationId()).isEqualTo(correlationId.toString());
            assertThat(unavailable.reason()).contains("2 attempts");
        });
        List<MessageEnvelope<JsonNode>> attempts = new ArrayList<>();
        sent.forEach(s -> attempts.add(codec.decode(s.json())));
        assertThat(attempts).hasSize(2);
        assertThat(attempts).extracting(MessageEnvelope::correlationId).containsOnly(correlationId.toString());
        assertThat(attempts).extracting(MessageEnvelope::attempt).containsExactly(1, 2);
        assertThat(attempts.get(1).payload()).isEqualTo(attempts.get(0).payload()); // same cursor and limit
    }

    @Test
    void aLateDuplicateReplyChangesNothing() throws Exception {
        CompletableFuture<ReviewListResult> result = client.fetch(provider, null, 10);
        Sent request = nextSend();
        String page = """
                {"items": [], "nextCursor": null}
                """;

        replyWithData(request, page);
        ReviewListResult first = await(result);

        assertThat(correlator.onReply(replyJson(codec.decode(request.json()), page))).isFalse();
        assertThat(first).isInstanceOf(ReviewListResult.Found.class);
    }

    @Test
    void limitsOneAndFiftyAreSentAsGiven() throws Exception {
        client.fetch(provider, null, 1);
        assertThat(codec.decode(nextSend().json()).payload().get("limit").asInt()).isEqualTo(1);
        client.fetch(provider, null, 50);
        assertThat(codec.decode(nextSend().json()).payload().get("limit").asInt()).isEqualTo(50);
    }

    @Test
    void aLimitOutsideOneToFiftyIsRejectedBeforeAnythingIsSent() {
        assertThatThrownBy(() -> client.fetch(provider, null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.fetch(provider, null, 51)).isInstanceOf(IllegalArgumentException.class);
        assertThat(sent).isEmpty();
    }

    private void replyWithData(Sent request, String data) {
        assertThat(correlator.onReply(replyJson(codec.decode(request.json()), data))).isTrue();
    }

    private String replyJson(MessageEnvelope<JsonNode> request, String data) {
        JsonNode tree;
        try {
            tree = EnvelopeCodec.defaultMapper().readTree(data);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
        return codec.encode(request.reply(KafkaOperations.CP_03_REVIEW_LIST.replyType(), Reply.ok(tree)));
    }

    private Sent nextSend() throws InterruptedException {
        Sent next = sent.poll(5, TimeUnit.SECONDS);
        assertThat(next).as("PP sent a CP-03 request").isNotNull();
        return next;
    }

    private static ReviewListResult await(CompletableFuture<ReviewListResult> result) throws Exception {
        return result.get(10, TimeUnit.SECONDS);
    }

    private record Sent(String topic, String key, String json) {
    }
}
