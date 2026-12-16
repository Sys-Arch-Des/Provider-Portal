package com.roomscanner.pp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.RetryPolicy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The first request waits until the reply listener is positioned, so a fast reply cannot be missed. */
class RequestReplyClientReadyGateTest {

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final List<String> sentJson = new CopyOnWriteArrayList<>();
    private final EnvelopeSender sender = (topic, key, json) -> {
        sentJson.add(json);
        return CompletableFuture.completedFuture(null);
    };

    private RequestReplyClient client(CompletableFuture<Void> ready, Duration readyTimeout) {
        return new RequestReplyClient(sender, new ReplyCorrelator(codec), codec,
                new RetryPolicy(0, Duration.ofSeconds(30)), ready, readyTimeout);
    }

    private void waitForSends(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (sentJson.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    @Test
    void nothingIsSentUntilTheListenerIsReady() throws Exception {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        try (RequestReplyClient client = client(ready, Duration.ofSeconds(30))) {
            client.request(KafkaOperations.PP_02_LIST_ROOMS, "k", Map.of());
            Thread.sleep(200);
            assertThat(sentJson).isEmpty();

            ready.complete(null);
            waitForSends(1);
            assertThat(sentJson).hasSize(1);
        }
    }

    @Test
    void aListenerThatNeverGetsReadyDoesNotBlockTheRequestForever() throws Exception {
        try (RequestReplyClient client = client(new CompletableFuture<>(), Duration.ofMillis(300))) {
            client.request(KafkaOperations.PP_02_LIST_ROOMS, "k", Map.of());

            waitForSends(1);
            assertThat(sentJson).hasSize(1);
        }
    }

    @Test
    void closingWhileWaitingSettlesTheRequestAndSendsNothing() throws Exception {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        RequestReplyClient client = client(ready, Duration.ofSeconds(30));
        CompletableFuture<RequestOutcome<JsonNode>> outcome =
                client.request(KafkaOperations.PP_02_LIST_ROOMS, "k", Map.of());

        client.close();
        ready.complete(null);

        assertThat(outcome.get(5, TimeUnit.SECONDS)).isInstanceOf(RequestOutcome.Unknown.class);
        Thread.sleep(200);
        assertThat(sentJson).isEmpty();
    }
}
