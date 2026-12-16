package com.roomscanner.pp.room.listing;

/** The contract's {@code Money} (§1.4): an amount in the currency's smallest unit, and its ISO 4217 code. */
public record Money(long amount, String currency) {
}
