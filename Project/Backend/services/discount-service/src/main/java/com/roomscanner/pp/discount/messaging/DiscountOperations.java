package com.roomscanner.pp.discount.messaging;

import com.roomscanner.pp.messaging.KafkaOperation;

/**
 * The internal request/reply Booking uses to price a quote (PP-08): Booking → Discounts.
 * Not part of the CP contract, so it is not in {@code KafkaOperations}; topic names as proposed in
 * the 2.5-2.6 design (§7 internal requests). Booking can't depend on this service, so it takes the names from the PP
 * API contract §2 ("PP-internal request/reply"), the agreed source; a shared constant can move to a library later.
 */
public final class DiscountOperations {

    public static final String QUOTE_REQUEST_TOPIC = "pp.discount.request";
    public static final String QUOTE_RESPONSE_TOPIC = "pp.discount.response";

    /** Request {@code { roomId, providerId }}; reply {@code { roomId, providerId, discountPackageId, discountPercent }}. */
    public static final KafkaOperation QUOTE = new KafkaOperation("PP-DISCOUNT-QUOTE",
            QUOTE_REQUEST_TOPIC, "discount.quote.request", QUOTE_RESPONSE_TOPIC, "discount.quote.response");

    private DiscountOperations() {
    }
}
