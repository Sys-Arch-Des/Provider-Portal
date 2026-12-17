package com.roomscanner.pp.discount.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.discount.service.DiscountService;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Answers Booking's quote lookups on {@code pp.discount.request} (PP-08). pp-messaging sends the reply to
 * {@code pp.discount.response} with the request's correlationId, attempt and key, so Booking matches it.
 *
 * <p>Read only, so a request delivered twice gets the same answer (at-least-once delivery is safe). A payload
 * without valid UUIDs gets a {@code VALIDATION_ERROR} reply; an unexpected failure becomes a retryable
 * {@code TEMPORARILY_UNAVAILABLE} reply (pp-messaging).
 */
@Component
@ConditionalOnProperty(name = "discount.responder.enabled", havingValue = "true", matchIfMissing = true)
public class DiscountQuoteResponder {

    public DiscountQuoteResponder(RequestResponder responder, DiscountService discounts) {
        responder.on(DiscountOperations.QUOTE, payload -> {
            UUID roomId = uuid(payload, "roomId");
            UUID providerId = uuid(payload, "providerId");
            if (roomId == null || providerId == null) {
                return Reply.failed(ErrorCode.VALIDATION_ERROR, "roomId and providerId must be UUIDs");
            }
            return Reply.ok(discounts.quoteDiscount(providerId, roomId));
        });
    }

    private static UUID uuid(JsonNode payload, String field) {
        if (payload == null || !payload.hasNonNull(field) || !payload.get(field).isTextual()) {
            return null;
        }
        try {
            return UUID.fromString(payload.get(field).asText());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
