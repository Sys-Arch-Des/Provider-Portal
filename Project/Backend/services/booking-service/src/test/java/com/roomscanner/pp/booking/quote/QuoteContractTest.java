package com.roomscanner.pp.booking.quote;

import com.fasterxml.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;

import com.roomscanner.pp.booking.BookingDatabasesTestSupport;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.Reply;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Shared PP v0.6.1 §4.3 fixtures and CP QuoteService.Stay canonicalization. */
class QuoteContractTest extends BookingDatabasesTestSupport {
    private static final String REQUEST = """
            {
              "messageId": "m-q-1",
              "correlationId": "quote-qr-001",
              "type": "booking.quote.request",
              "timestamp": "2026-12-01T15:00:00Z",
              "attempt": 1,
              "payload": {
                "quoteRequestId": "qr-001",
                "customerId": "c-9",
                "platformId": "platform-14",
                "roomId": "r-3",
                "checkIn": "2027-01-10",
                "checkOut": "2027-01-12",
                "quantity": 1,
                "adults": 2,
                "children": 0
              }
            }
            """;
    private static final String RESPONSE = """
            {
              "messageId": "m-q-2",
              "correlationId": "quote-qr-001",
              "type": "booking.quote.response",
              "timestamp": "2026-12-01T15:00:01Z",
              "attempt": 1,
              "payload": {
                "data": {
                  "quoteId": "q-1",
                  "quoteRequestId": "qr-001",
                  "platformId": "platform-14",
                  "providerId": "p-1",
                  "branchId": "br-1",
                  "roomId": "r-3",
                  "checkIn": "2027-01-10",
                  "checkOut": "2027-01-12",
                  "quantity": 1,
                  "adults": 2,
                  "children": 0,
                  "membership": "PREMIUM",
                  "discountPackageId": "d-1",
                  "subtotalAmount": {
                    "amount": 13334,
                    "currency": "USD"
                  },
                  "discountAmount": {
                    "amount": 1334,
                    "currency": "USD"
                  },
                  "totalAmount": {
                    "amount": 12000,
                    "currency": "USD"
                  },
                  "expiresAt": "2026-12-01T15:10:01Z",
                  "inventoryHoldStatus": "HELD"
                }
              }
            }
            """;

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final QuoteService service = new QuoteService(new QuoteDirectory(DATABASES_UNDER_TEST),
            DATABASES_UNDER_TEST, customer -> { throw new AssertionError("unexpected CP-04"); },
            (room, provider) -> { throw new AssertionError("unexpected discount lookup"); },
            (db, request, route, discount) -> {
                throw new AssertionError("Rejected requests must never reach inventory");
            }, Clock.systemUTC());

    @BeforeEach
    void reset() {
        emptyAllTables();
    }

    @Test
    void matchesPartnerStayHashAndPremiumReply() {
        var envelope = codec.decode(REQUEST);
        var request = codec.convert(envelope.payload(), QuoteRequest.class);
        assertThat(request.stayHash()).isEqualTo("042b905e01bc862577f6f2e00edcda83cf1faaeddd8e94f3a2553b2f6ccb9728");
        var expected = codec.decode(RESPONSE);
        var quote = codec.convert(expected.payload().get("data"), QuoteResponse.class);
        var reply = envelope.reply("booking.quote.response", Reply.ok(quote));
        var actual = codec.decode(codec.encode(reply));
        assertThat(actual.correlationId()).isEqualTo(expected.correlationId());
        assertThat(actual.type()).isEqualTo(expected.type());
        assertThat(actual.payload()).isEqualTo(expected.payload());
    }

    @Test
    void unknownOpaqueRoomAndChangedCustomerAreFinalErrors() {
        assertFinalError(REQUEST, "ROOM_NOT_FOUND");
        assertFinalError(REQUEST.replace("c-9", "c-10"), "IDEMPOTENCY_CONFLICT");
    }

    @Test
    void invalidStayDoesNotConsumeTheKey() {
        assertFinalError(REQUEST.replace("2027-01-12", "2027-01-10"), "VALIDATION_ERROR");
        assertFinalError(REQUEST, "ROOM_NOT_FOUND");
    }

    @Test
    void aStayLongerThanThirtyNightsIsAValidationErrorAndDoesNotConsumeTheKey() {
        assertFinalError(REQUEST.replace("2027-01-12", "2027-02-10"), "VALIDATION_ERROR");
        assertFinalError(REQUEST, "ROOM_NOT_FOUND");
    }

    @Test
    void nonStringIdentityAndArrayDatesCannotClaimTheKey() {
        assertFinalError(REQUEST.replace("\"c-9\"", "9"), "VALIDATION_ERROR");
        assertFinalError(REQUEST.replace("\"2027-01-10\"", "[2027,1,10]"), "VALIDATION_ERROR");
        assertFinalError(REQUEST, "ROOM_NOT_FOUND");
    }

    @Test
    void missingChildrenDoesNotDefaultToZero() {
        var payload = (ObjectNode) codec.decode(REQUEST).payload();
        payload.remove("children");
        assertThat(service.handlePayload(codec, payload).error().code()).isEqualTo("VALIDATION_ERROR");
    }

    private void assertFinalError(String json, String code) {
        var envelope = codec.decode(json);
        var result = service.handlePayload(codec, envelope.payload());
        var reply = envelope.reply("booking.quote.response", result);
        var payload = codec.decode(codec.encode(reply)).payload();
        assertThat(payload.has("data")).isFalse();
        assertThat(payload.at("/error/code").asText()).isEqualTo(code);
        assertThat(payload.at("/error/message").asText()).isNotBlank();
        assertThat(payload.at("/error/retryable").asBoolean(true)).isFalse();
    }
}
