package com.roomscanner.pp.discount.messaging;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Reply data for a quote lookup. With no usable package, {@code discountPackageId} is null and
 * {@code discountPercent} is 0, so Booking prices the room in full. Booking applies the percentage only for a
 * Premium customer (CP-04) and computes the amounts itself.
 */
public record DiscountQuote(UUID roomId, UUID providerId, UUID discountPackageId, BigDecimal discountPercent) {

    public static DiscountQuote none(UUID roomId, UUID providerId) {
        return new DiscountQuote(roomId, providerId, null, BigDecimal.ZERO);
    }
}
