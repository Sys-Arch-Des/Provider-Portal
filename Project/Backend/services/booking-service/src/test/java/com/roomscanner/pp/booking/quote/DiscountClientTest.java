package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.booking.quote.DiscountClient.RoomDiscount;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.messaging.requestreply.ReplyCorrelator;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** PP-DISCOUNT-QUOTE with the real pp-messaging client and a Discount Service that answers in memory. */
class DiscountClientTest {

    private static final UUID ROOM = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID PROVIDER = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID PACKAGE = UUID.fromString("00000000-0000-0000-0000-000000000003");

    private record Sent(String topic, String key, MessageEnvelope<JsonNode> envelope) {}

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    /** Null means the Discount Service stays silent. */
    private volatile Reply<?> answer;
    private final RequestReplyClient requests = new RequestReplyClient((topic, key, json) -> {
        MessageEnvelope<JsonNode> request = codec.decode(json);
        sent.add(new Sent(topic, key, request));
        if (answer != null) {
            correlator.onReply(codec.encode(request.reply("discount.quote.response", answer)));
        }
        return CompletableFuture.completedFuture(null);
    }, correlator, codec, RetryPolicy.DEFAULT);

    @AfterEach
    void close() {
        requests.close();
    }

    private RoomDiscount lookUp() {
        return new DiscountClient(requests).lookUp(ROOM, PROVIDER);
    }

    private void answers(UUID room, UUID provider, UUID packageId, String percent) {
        String id = packageId == null ? "null" : "\"" + packageId + "\"";
        answer = Reply.ok(json("""
                {"roomId": "%s", "providerId": "%s", "discountPackageId": %s, "discountPercent": %s}
                """.formatted(room, provider, id, percent)));
    }

    private static JsonNode json(String text) {
        try {
            return EnvelopeCodec.defaultMapper().readTree(text);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Test
    void asksOnTheContractTopicAndReturnsThePackage() {
        answers(ROOM, PROVIDER, PACKAGE, "12.35");

        assertThat(lookUp()).isEqualTo(new RoomDiscount(ROOM, PROVIDER, PACKAGE, new BigDecimal("12.35")));
        assertThat(sent).singleElement().satisfies(request -> {
            assertThat(request.topic()).isEqualTo("pp.discount.request");
            assertThat(request.key()).isEqualTo(ROOM.toString());
            assertThat(request.envelope().type()).isEqualTo("discount.quote.request");
            assertThat(request.envelope().payload())
                    .isEqualTo(json("{\"roomId\": \"%s\", \"providerId\": \"%s\"}".formatted(ROOM, PROVIDER)));
        });
    }

    @Test
    void aRoomWithNoPackageHasNoDiscount() {
        answers(ROOM, PROVIDER, null, "0");

        assertThat(lookUp().discountPackageId()).isNull();
    }

    @Test
    void theCapItselfIsAllowed() {
        answers(ROOM, PROVIDER, PACKAGE, "90.00");

        assertThat(lookUp().discountPercent()).isEqualByComparingTo("90");
    }

    @ParameterizedTest
    @ValueSource(strings = {"90.01", "100", "0", "-5", "10.005", "null", "\"ten\""})
    void aPercentageOutsideTheContractIsNotUsed(String percent) {
        answers(ROOM, PROVIDER, PACKAGE, percent);

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class);
    }

    @Test
    void aPercentageWithoutAPackageIsNotUsed() {
        answers(ROOM, PROVIDER, null, "10");

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class);
    }

    @ParameterizedTest
    @CsvSource({"true, false", "false, true"})
    void anAnswerForAnotherRoomOrProviderIsNotUsed(boolean sameRoom, boolean sameProvider) {
        answers(sameRoom ? ROOM : PACKAGE, sameProvider ? PROVIDER : PACKAGE, PACKAGE, "10");

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class);
    }

    @Test
    void anEmptyAnswerIsNotUsed() {
        answer = new Reply<>(json("null"), null);

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TEMPORARILY_UNAVAILABLE", "VALIDATION_ERROR"})
    void anErrorIsNotAnAnswerAboutTheRoom(String code) {
        answer = Reply.failed(code, "discount text", false);

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class).hasMessageContaining(code);
    }

    @Test
    void noReplyEndsAfterOneAttemptOfOneSecond() {
        long start = System.nanoTime();

        assertThatThrownBy(this::lookUp).isInstanceOf(QuoteUnavailable.class);

        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .isBetween(Duration.ofMillis(900), Duration.ofMillis(1900));
        assertThat(sent).hasSize(1);
    }
}
