package com.roomscanner.pp.booking.quote;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

import com.roomscanner.pp.booking.quote.CustomerMembership.Tier;

/**
 * What the quote is priced with, frozen in it. {@code membership} is the tier PP priced with, so an expired Premium is
 * {@code STANDARD}; an eligible Premium on a room with no package stays {@code PREMIUM} with no package (D22).
 * {@code providerId} is the provider the Discount Service was asked about, or null when it was not asked.
 */
record QuoteDiscount(Tier membership, UUID providerId, UUID packageId, BigDecimal percent) {

    static final QuoteDiscount STANDARD = new QuoteDiscount(Tier.STANDARD, null, null, BigDecimal.ZERO);

    /** Rounded up once, on the full subtotal, to the minor unit (contract §4.3 step 3): 13334 at 10 % gives 1334. */
    long amountOff(long subtotal) {
        return BigDecimal.valueOf(subtotal).multiply(percent)
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.CEILING).longValueExact();
    }
}
