package com.roomscanner.pp.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * JSON wire format for {@link MessageEnvelope} (contract §1.2): UTF-8 JSON, ISO 8601 UTC timestamps.
 * Behaves like CP's {@code EnvelopeCodec}, so both sides accept exactly the same messages.
 *
 * <p>The codec keeps its own mapper so the wire format does not change with a service's Jackson settings.
 * Unknown fields are ignored so either side can add fields without breaking the other.
 */
public final class EnvelopeCodec {

    private static final TypeReference<MessageEnvelope<JsonNode>> TREE_ENVELOPE = new TypeReference<>() {
    };

    private final ObjectMapper mapper;

    public EnvelopeCodec() {
        this(defaultMapper());
    }

    public EnvelopeCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public static ObjectMapper defaultMapper() {
        return JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }

    public String encode(MessageEnvelope<?> envelope) {
        try {
            return mapper.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot serialise envelope of type " + envelope.type(), e);
        }
    }

    /** Parses and validates an envelope; the payload stays a JSON tree until the handler converts it. */
    public MessageEnvelope<JsonNode> decode(String json) {
        MessageEnvelope<JsonNode> envelope = parse(json);
        requireText(envelope.messageId(), "messageId");
        requireText(envelope.correlationId(), "correlationId");
        requireText(envelope.type(), "type");
        if (envelope.timestamp() == null) {
            throw new InvalidEnvelopeException("Missing timestamp");
        }
        if (envelope.attempt() != null && envelope.attempt() < 1) {
            throw new InvalidEnvelopeException("attempt must start at 1");
        }
        if (envelope.payload() == null || !envelope.payload().isObject()) {
            throw new InvalidEnvelopeException("payload must be a JSON object");
        }
        return envelope;
    }

    public JsonNode toTree(Object value) {
        return mapper.valueToTree(value);
    }

    public <T> T convert(JsonNode node, Class<T> type) {
        try {
            return mapper.treeToValue(node, type);
        } catch (JsonProcessingException e) {
            throw new InvalidEnvelopeException("Payload does not match " + type.getSimpleName(), e);
        }
    }

    private MessageEnvelope<JsonNode> parse(String json) {
        MessageEnvelope<JsonNode> envelope;
        try {
            envelope = mapper.readValue(json, TREE_ENVELOPE);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new InvalidEnvelopeException("Not a valid envelope JSON object", e);
        }
        if (envelope == null) {
            throw new InvalidEnvelopeException("Empty message");
        }
        return envelope;
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidEnvelopeException("Missing " + field);
        }
    }

    /** Thrown for a message that is not a valid contract envelope. Consumers log and skip it. */
    public static final class InvalidEnvelopeException extends RuntimeException {
        public InvalidEnvelopeException(String message) {
            super(message);
        }

        public InvalidEnvelopeException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
