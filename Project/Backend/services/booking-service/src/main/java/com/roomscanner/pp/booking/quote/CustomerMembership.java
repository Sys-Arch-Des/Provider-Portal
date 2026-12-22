package com.roomscanner.pp.booking.quote;

import java.time.Instant;

/**
 * CP-04 reply data (contract §6), evaluated by CP at the time of the request.
 * {@code premiumUntil} may be null; whether the customer gets the discount is decided when the quote is priced.
 */
record CustomerMembership(String customerId, Tier membership, Instant premiumUntil) {

    enum Tier { STANDARD, PREMIUM }
}
