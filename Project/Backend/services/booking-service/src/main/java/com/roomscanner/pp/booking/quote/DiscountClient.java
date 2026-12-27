package com.roomscanner.pp.booking.quote;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.requestreply.RequestOutcome;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import org.springframework.stereotype.Component;

/** Asks the Discount Service for a room's active package. Only an eligible Premium customer needs it (contract §4.3). */
@Component
class DiscountClient {

    /** PP-internal, so not in {@code KafkaOperations}. The names come from the PP contract §2. */
    static final KafkaOperation QUOTE = new KafkaOperation("PP-DISCOUNT-QUOTE",
            "pp.discount.request", "discount.quote.request", "pp.discount.response", "discount.quote.response");

    private static final Duration LIMIT = Duration.ofSeconds(1); // D24
    private static final BigDecimal MAX_PERCENT = BigDecimal.valueOf(90); // D23

    /** Reply data. A room with no active package of this provider has a null package and 0 percent. */
    record RoomDiscount(UUID roomId, UUID providerId, UUID discountPackageId, BigDecimal discountPercent) {

        private boolean answers(UUID room, UUID provider) {
            if (!room.equals(roomId) || !provider.equals(providerId) || discountPercent == null) {
                return false;
            }
            if (discountPackageId == null) {
                return discountPercent.signum() == 0;
            }
            return discountPercent.signum() > 0 && discountPercent.compareTo(MAX_PERCENT) <= 0
                    && discountPercent.stripTrailingZeros().scale() <= 2; // the quote stores two decimals
        }
    }

    private final RequestReplyClient requests;

    DiscountClient(RequestReplyClient requests) {
        this.requests = requests;
    }

    /**
     * Blocks for about 1 s at most. Do not call it inside a database transaction.
     *
     * @throws QuoteUnavailable no usable answer. Never quote the full price instead: the customer may have a discount
     */
    RoomDiscount lookUp(UUID roomId, UUID providerId) {
        var outcome = SingleAttempt.ask(requests, QUOTE, roomId.toString(),
                Map.of("roomId", roomId, "providerId", providerId), RoomDiscount.class, LIMIT);
        if (outcome instanceof RequestOutcome.ErrorReply<RoomDiscount> reply) {
            throw new QuoteUnavailable(QUOTE.id() + " answered " + reply.error().code() + SingleAttempt.correlation(reply));
        }
        if (outcome instanceof RequestOutcome.Success<RoomDiscount> reply && reply.data() != null
                && reply.data().answers(roomId, providerId)) {
            return reply.data();
        }
        throw new QuoteUnavailable(QUOTE.id() + " reply cannot be used for this room" + SingleAttempt.correlation(outcome));
    }
}
