package com.roomscanner.pp.rating.cp;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * M2-38a with a test responder instead of Kafka: the real {@link RequestReplyClient} and {@link ReplyCorrelator}
 * from pp-messaging, a sender that records what PP publishes, and replies handed straight to the correlator.
 * {@link RatingStatsKafkaTest} runs the same path over a real broker.
 */
class RatingStatsClientTest {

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
    private final RatingStatsClient client = new RatingStatsClient(requests, PLATFORM);

    private final UUID provider = UUID.randomUUID();

    @AfterEach
    void close() {
        requests.close();
    }

    @Test
    void asksForAllFourMetricsOfTheProviderOnTheRatingTopic() throws Exception {
        client.fetch(provider);

        Sent request = nextSend();
        MessageEnvelope<JsonNode> envelope = codec.decode(request.json());
        assertThat(request.topic()).isEqualTo("rs.cp.rating.request");
        assertThat(request.key()).isEqualTo(provider.toString());
        assertThat(envelope.type()).isEqualTo("rating.stats.request");
        assertThat(envelope.attempt()).isEqualTo(1);
        assertThat(envelope.payload().get("platformId").asText()).isEqualTo(PLATFORM);
        assertThat(envelope.payload().get("providerId").asText()).isEqualTo(provider.toString());
        List<String> metrics = new ArrayList<>();
        envelope.payload().get("metrics").forEach(metric -> metrics.add(metric.asText()));
        assertThat(metrics).containsExactly("OVERALL", "SERVICE", "FRIENDLINESS", "ROOM");
    }

    @Test
    void keepsCpCountsPercentagesAndNullAveragesAsSent() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);

        replyWithData(nextSend(), statistics(provider));

        RatingStatsResult.Found found = (RatingStatsResult.Found) await(result);
        RatingStatistics stats = found.statistics();
        assertThat(stats.overall().average()).isEqualByComparingTo("4.6");
        assertThat(stats.overall().count()).isEqualTo(10);

        RatingStatistics.Subcategory service = stats.subcategory(RatingMetric.SERVICE).orElseThrow();
        assertThat(service.average()).isEqualByComparingTo("4.2");
        assertThat(service.presetOptions()).singleElement().satisfies(option -> {
            assertThat(option.optionId()).isEqualTo("svc-high-1");
            assertThat(option.label()).isEqualTo("Quick service");
            assertThat(option.starGroup()).isEqualTo("4-5");
            assertThat(option.count()).isEqualTo(4);
            assertThat(option.percentage()).isEqualByComparingTo("33.3"); // CP's D8 figure, not 4 / 10
        });

        // No ratings yet: count 0 and a null average, never 0.
        RatingStatistics.Subcategory room = stats.subcategory(RatingMetric.ROOM).orElseThrow();
        assertThat(room.count()).isZero();
        assertThat(room.average()).isNull();
    }

    @Test
    void aProviderWithNoRatingsKeepsANullOverallAverage() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);

        replyWithData(nextSend(), """
                {"providerId": "%s",
                 "overall": {"average": null, "count": 0},
                 "subcategories": {
                   "SERVICE": {"average": null, "count": 0, "presetOptions": []},
                   "FRIENDLINESS": {"average": null, "count": 0, "presetOptions": []},
                   "ROOM": {"average": null, "count": 0, "presetOptions": []}}}
                """.formatted(provider));

        RatingStatistics stats = ((RatingStatsResult.Found) await(result)).statistics();
        assertThat(stats.overall().average()).isNull();
        assertThat(stats.overall().count()).isZero();
    }

    @Test
    void aReplyWithAnotherCorrelationIdIsIgnoredAndTheMatchingOneIsUsed() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);
        Sent request = nextSend();
        MessageEnvelope<JsonNode> envelope = codec.decode(request.json());

        MessageEnvelope<JsonNode> stranger = new MessageEnvelope<>(envelope.messageId(), UUID.randomUUID().toString(),
                envelope.type(), envelope.timestamp(), envelope.attempt(), envelope.payload());
        assertThat(correlator.onReply(replyJson(stranger, statistics(provider)))).isFalse();
        assertThat(result).isNotDone();

        replyWithData(request, statistics(provider));

        RatingStatsResult outcome = await(result);
        assertThat(outcome).isInstanceOf(RatingStatsResult.Found.class);
        assertThat(outcome.correlationId()).isEqualTo(envelope.correlationId());
    }

    @Test
    void aReplyAboutAnotherProviderIsNotUsed() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);

        replyWithData(nextSend(), statistics(UUID.randomUUID()));

        RatingStatsResult outcome = await(result);
        assertThat(outcome).isInstanceOfSatisfying(RatingStatsResult.Unavailable.class, unavailable -> {
            assertThat(unavailable.reason()).contains("not " + provider);
            assertThat(unavailable.code()).isEqualTo(ErrorCode.TEMPORARILY_UNAVAILABLE);
        });
    }

    @Test
    void aReplyMissingARequestedSubcategoryIsNotUsed() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);

        replyWithData(nextSend(), """
                {"providerId": "%s", "overall": {"average": 4.6, "count": 10},
                 "subcategories": {"SERVICE": {"average": 4.2, "count": 10, "presetOptions": []}}}
                """.formatted(provider));

        assertThat(await(result)).isInstanceOfSatisfying(RatingStatsResult.Unavailable.class,
                unavailable -> assertThat(unavailable.reason()).contains("FRIENDLINESS"));
    }

    @Test
    void aReplyThatDoesNotFitTheSchemaIsUnavailableNotAnException() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);

        replyWithData(nextSend(), """
                {"providerId": "%s", "overall": {"average": "not a number", "count": 10}}
                """.formatted(provider));

        assertThat(await(result)).isInstanceOfSatisfying(RatingStatsResult.Unavailable.class,
                unavailable -> assertThat(unavailable.attempts()).isOne());
    }

    @Test
    void aReplyThatDoesNotFitTheSchemaKeepsTheAttemptsSent() throws Exception {
        // M2-38c: the request log must show the real attempt, not 1, when the reply to the resend does not fit.
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);
        nextSend();
        Sent resend = nextSend(); // no reply to the first attempt within 300 ms

        replyWithData(resend, """
                {"providerId": "%s", "overall": {"average": "not a number", "count": 10}}
                """.formatted(provider));

        assertThat(codec.decode(resend.json()).attempt()).isEqualTo(2);
        assertThat(await(result)).isInstanceOfSatisfying(RatingStatsResult.Unavailable.class,
                unavailable -> assertThat(unavailable.attempts()).isEqualTo(2));
    }

    @Test
    void aFinalErrorFromCpIsADefinitiveRefusal() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);
        Sent request = nextSend();

        correlator.onReply(codec.encode(codec.decode(request.json()).reply("rating.stats.response",
                Reply.failed(ErrorCode.FORBIDDEN, "Provider is not on this platform"))));

        assertThat(await(result)).isInstanceOfSatisfying(RatingStatsResult.Refused.class, refused ->
                assertThat(refused.error()).isEqualTo(
                        new ReplyError("FORBIDDEN", "Provider is not on this platform", false)));
    }

    @Test
    void aRetryableErrorFromCpIsUnavailableNotARefusal() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);
        Sent request = nextSend();

        correlator.onReply(codec.encode(codec.decode(request.json()).reply("rating.stats.response",
                Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Review shard is down"))));

        assertThat(await(result)).isInstanceOfSatisfying(RatingStatsResult.Unavailable.class, unavailable -> {
            assertThat(unavailable.code()).isEqualTo(ErrorCode.TEMPORARILY_UNAVAILABLE);
            assertThat(unavailable.reason()).contains("TEMPORARILY_UNAVAILABLE");
        });
    }

    @Test
    void noReplyResendsUnderTheSameCorrelationIdThenEndsAsTemporarilyUnavailable() throws Exception {
        UUID correlationId = UUID.randomUUID();

        RatingStatsResult outcome = await(client.fetch(provider, correlationId));

        assertThat(outcome).isInstanceOfSatisfying(RatingStatsResult.Unavailable.class, unavailable -> {
            assertThat(unavailable.correlationId()).isEqualTo(correlationId.toString());
            assertThat(unavailable.reason()).contains("2 attempts");
        });
        List<MessageEnvelope<JsonNode>> attempts = new ArrayList<>();
        sent.forEach(s -> attempts.add(codec.decode(s.json())));
        assertThat(attempts).hasSize(2);
        assertThat(attempts).extracting(MessageEnvelope::correlationId).containsOnly(correlationId.toString());
        assertThat(attempts).extracting(MessageEnvelope::attempt).containsExactly(1, 2);
        assertThat(attempts.get(1).messageId()).isNotEqualTo(attempts.get(0).messageId());
        assertThat(attempts.get(1).payload()).isEqualTo(attempts.get(0).payload());
    }

    @Test
    void aLateDuplicateReplyChangesNothing() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);
        Sent request = nextSend();

        replyWithData(request, statistics(provider));
        RatingStatsResult first = await(result);

        assertThat(correlator.onReply(replyJson(codec.decode(request.json()), statistics(provider)))).isFalse();
        assertThat(first).isInstanceOf(RatingStatsResult.Found.class);
    }

    /** The CP contract's CP-02 example, with a ROOM subcategory that has no ratings yet. */
    static String statistics(UUID provider) {
        return """
                {"providerId": "%s",
                 "overall": {"average": 4.6, "count": 10},
                 "subcategories": {
                   "SERVICE": {"average": 4.2, "count": 10, "presetOptions": [
                     {"optionId": "svc-high-1", "label": "Quick service", "starGroup": "4-5",
                      "count": 4, "percentage": 33.3}]},
                   "FRIENDLINESS": {"average": 4.8, "count": 10, "presetOptions": []},
                   "ROOM": {"average": null, "count": 0, "presetOptions": []}}}
                """.formatted(provider);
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
        return codec.encode(request.reply(KafkaOperations.CP_02_RATING_STATS.replyType(), Reply.ok(tree)));
    }

    private Sent nextSend() throws InterruptedException {
        Sent next = sent.poll(5, TimeUnit.SECONDS);
        assertThat(next).as("PP sent a CP-02 request").isNotNull();
        return next;
    }

    private static RatingStatsResult await(CompletableFuture<RatingStatsResult> result) throws Exception {
        return result.get(10, TimeUnit.SECONDS);
    }

    private record Sent(String topic, String key, String json) {
    }
}
