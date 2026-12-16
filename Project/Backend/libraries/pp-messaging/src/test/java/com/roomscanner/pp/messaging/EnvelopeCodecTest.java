package com.roomscanner.pp.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EnvelopeCodecTest {

    private static final String CONTRACT_EXAMPLE = """
            {
              "messageId": "m-op-1", "correlationId": "corr-op-1", "type": "payment.operation.request",
              "timestamp": "2026-12-02T10:00:00Z", "attempt": 1,
              "payload": {
                "operationId": "op-return-1", "idempotencyKey": "pp-booking-b-1-return-v1",
                "operation": "RETURN_PAYOUT", "amount": { "amount": 12000, "currency": "USD" }
              }
            }
            """;

    private final EnvelopeCodec codec = new EnvelopeCodec();

    @Test
    void decodesTheContractExample() {
        MessageEnvelope<JsonNode> envelope = codec.decode(CONTRACT_EXAMPLE);

        assertThat(envelope.messageId()).isEqualTo("m-op-1");
        assertThat(envelope.correlationId()).isEqualTo("corr-op-1");
        assertThat(envelope.type()).isEqualTo("payment.operation.request");
        assertThat(envelope.timestamp()).isEqualTo(Instant.parse("2026-12-02T10:00:00Z"));
        assertThat(envelope.attempt()).isEqualTo(1);
        assertThat(envelope.payload().at("/amount/amount").asInt()).isEqualTo(12000);
    }

    @Test
    void encodesExactlyTheSixFieldsInContractOrder() throws Exception {
        String json = codec.encode(MessageEnvelope.request("booking.quote.request", Map.of("orderId", "o-1")));

        assertThat(EnvelopeCodec.defaultMapper().readTree(json).fieldNames()).toIterable()
                .containsExactly("messageId", "correlationId", "type", "timestamp", "attempt", "payload");
        assertThat(json).containsPattern("\"timestamp\":\"\\d{4}-\\d{2}-\\d{2}T[^\"]*Z\"");
    }

    @Test
    void eventCarriesCorrelationIdAndNoAttempt() {
        String json = codec.encode(MessageEnvelope.event("booking.outcome.changed", "corr-1", Map.of("v", 1)));

        MessageEnvelope<JsonNode> decoded = codec.decode(json);

        assertThat(json).doesNotContain("attempt");
        assertThat(decoded.correlationId()).isEqualTo("corr-1");
        assertThat(decoded.attempt()).isNull();
    }

    @Test
    void okReplyHasOnlyData() {
        MessageEnvelope<?> reply = MessageEnvelope.request("t.request", Map.of())
                .reply("t.response", Reply.ok(Map.of("quoteId", "q-1")));

        JsonNode payload = codec.decode(codec.encode(reply)).payload();

        assertThat(payload.fieldNames()).toIterable().containsExactly("data");
        assertThat(payload.at("/data/quoteId").asText()).isEqualTo("q-1");
    }

    @Test
    void failedReplyHasOnlyErrorWithCodeMessageAndRetryable() {
        MessageEnvelope<?> reply = MessageEnvelope.request("t.request", Map.of())
                .reply("t.response", Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "try later"));

        JsonNode payload = codec.decode(codec.encode(reply)).payload();

        assertThat(payload.fieldNames()).toIterable().containsExactly("error");
        assertThat(payload.get("error").fieldNames()).toIterable().containsExactly("code", "message", "retryable");
        assertThat(payload.at("/error/retryable").asBoolean()).isTrue();
    }

    @Test
    void ignoresUnknownFields() {
        String withExtraField = CONTRACT_EXAMPLE.replace("\"messageId\"", "\"schemaVersion\": 2, \"messageId\"");

        assertThat(codec.decode(withExtraField).type()).isEqualTo("payment.operation.request");
    }

    @Test
    void rejectsMissingCorrelationId() {
        assertThatThrownBy(() -> codec.decode(CONTRACT_EXAMPLE.replace("\"correlationId\": \"corr-op-1\",", "")))
                .isInstanceOf(InvalidEnvelopeException.class).hasMessageContaining("correlationId");
    }

    @Test
    void rejectsAttemptBelowOne() {
        assertThatThrownBy(() -> codec.decode(CONTRACT_EXAMPLE.replace("\"attempt\": 1", "\"attempt\": 0")))
                .isInstanceOf(InvalidEnvelopeException.class).hasMessageContaining("attempt");
    }

    @Test
    void rejectsPayloadThatIsNotAnObject() {
        assertThatThrownBy(() -> codec.decode("""
                {"messageId":"m","correlationId":"c","type":"t","timestamp":"2026-12-11T00:00:00Z","payload":"x"}
                """)).isInstanceOf(InvalidEnvelopeException.class).hasMessageContaining("payload");
    }

    @Test
    void rejectsTextThatIsNotJson() {
        assertThatThrownBy(() -> codec.decode("not json")).isInstanceOf(InvalidEnvelopeException.class);
    }
}
