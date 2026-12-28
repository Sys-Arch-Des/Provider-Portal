package com.roomscanner.pp.booking.quote;

import java.time.Instant;
import java.time.LocalDate;

/** PP-08 success at issuance. This is not a live inventory status query. */
record QuoteResponse(String quoteId, String quoteRequestId, String platformId, String providerId,
                     String branchId, String roomId, LocalDate checkIn, LocalDate checkOut,
                     int quantity, int adults, int children, String membership, String discountPackageId,
                     Money subtotalAmount, Money discountAmount, Money totalAmount,
                     Instant expiresAt, String inventoryHoldStatus) {
    record Money(long amount, String currency) {}
}
