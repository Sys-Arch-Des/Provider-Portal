package com.roomscanner.pp.booking.quote;

import java.time.Instant;

/**
 * CP-04 reply data (contract §6), evaluated by CP at the time of the request.
 * {@code premiumUntil} may be null.
 */
record CustomerMembership(String customerId, Tier membership, Instant premiumUntil) {

    enum Tier { STANDARD, PREMIUM }

    /** Premium is a yearly subscription: it counts until, not at, {@code premiumUntil}, and a null date never counts. */
    boolean isPremiumAt(Instant quoteTime) {
        return membership == Tier.PREMIUM && premiumUntil != null && premiumUntil.isAfter(quoteTime);
    }
}
