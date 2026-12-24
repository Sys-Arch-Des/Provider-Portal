package com.roomscanner.pp.rating.cp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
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
 * M2-38c: decision D1 with its real count, the initial request plus exactly three resends, on the real pp-messaging
 * client. pp-messaging's timer cannot be replaced by a fake clock, so the 5 s reply timeout is shortened to 200 ms;
 * the cache expiry, which is ours, uses a fake clock in RatingCacheTest.
 */
class RatingStatsD1Test {

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final LinkedBlockingQueue<String> sent = new LinkedBlockingQueue<>();
    private final RequestReplyClient requests = new RequestReplyClient(
            (topic, key, json) -> {
                sent.add(json);
                return CompletableFuture.completedFuture(null);
            },
            correlator, codec, new RetryPolicy(3, Duration.ofMillis(200)));
    private final RatingStatsClient client = new RatingStatsClient(requests, "platform-14");

    private final UUID provider = UUID.randomUUID();

    @AfterEach
    void close() {
        requests.close();
    }

    @Test
    void noReplySendsTheInitialRequestAndThreeResendsWithTheSameIdsThenStops() throws Exception {
        UUID correlationId = UUID.randomUUID();

        RatingStatsResult result = client.fetch(provider, correlationId).get(5, TimeUnit.SECONDS);
        Thread.sleep(600); // three more timeouts: a fifth attempt would have been sent by now

        List<MessageEnvelope<JsonNode>> attempts = new ArrayList<>();
        sent.forEach(json -> attempts.add(codec.decode(json)));
        assertThat(attempts).extracting(MessageEnvelope::attempt).containsExactly(1, 2, 3, 4);
        assertThat(attempts).extracting(MessageEnvelope::correlationId).containsOnly(correlationId.toString());
        assertThat(attempts).extracting(MessageEnvelope::messageId).doesNotHaveDuplicates();
        // Same business IDs on every attempt: platform, provider and metrics do not change.
        assertThat(attempts).extracting(MessageEnvelope::payload).containsOnly(attempts.getFirst().payload());
        assertThat(result).isInstanceOfSatisfying(RatingStatsResult.Unavailable.class, unavailable -> {
            assertThat(unavailable.attempts()).isEqualTo(4);
            assertThat(unavailable.code().name()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        });
    }

    @Test
    void aDefinitiveReplyStopsTheResendsAndALateDuplicateIsIgnored() throws Exception {
        CompletableFuture<RatingStatsResult> result = client.fetch(provider);
        MessageEnvelope<JsonNode> first = codec.decode(sent.poll(5, TimeUnit.SECONDS));
        MessageEnvelope<JsonNode> second = codec.decode(sent.poll(5, TimeUnit.SECONDS));
        assertThat(second.attempt()).isEqualTo(2);

        String reply = codec.encode(second.reply(KafkaOperations.CP_02_RATING_STATS.replyType(),
                Reply.ok(EnvelopeCodec.defaultMapper().readTree(RatingStatsClientTest.statistics(provider)))));
        assertThat(correlator.onReply(reply)).isTrue();
        RatingStatsResult found = result.get(5, TimeUnit.SECONDS);
        Thread.sleep(600);

        assertThat(found).isInstanceOfSatisfying(RatingStatsResult.Found.class,
                ok -> assertThat(ok.attempts()).isEqualTo(2));
        // No third attempt after the reply, and the reply to attempt 1 arriving late changes nothing.
        assertThat(sent.stream().map(codec::decode).map(MessageEnvelope::attempt).toList()).noneMatch(a -> a > 2);
        String late = codec.encode(first.reply(KafkaOperations.CP_02_RATING_STATS.replyType(),
                Reply.ok(EnvelopeCodec.defaultMapper().readTree(RatingStatsClientTest.statistics(provider)))));
        assertThat(correlator.onReply(late)).isFalse();
    }
}
