package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;

import com.roomscanner.pp.booking.quote.CustomerMembership.Tier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QuoteDiscountTest {

    @ParameterizedTest
    @CsvSource({
            "13334, 10.00, 1334", // contract example: 1333.4 is rounded up
            "13330, 10, 1333",    // exact: nothing to round
            "1, 0.01, 1",
            "10, 90, 9",          // D23: at least 1 minor unit is left from 10 up
            "0, 10, 0",
            "13334, 0, 0",
            "999, 33.33, 333",    // 332.9667
            "9007199254740993, 90, 8106479329266894"}) // 2^53 + 1 is not exact in a double
    void roundsUpOnceInExactDecimals(long subtotal, BigDecimal percent, long expected) {
        assertThat(new QuoteDiscount(Tier.PREMIUM, UUID.randomUUID(), UUID.randomUUID(), percent).amountOff(subtotal)).isEqualTo(expected);
    }
}
