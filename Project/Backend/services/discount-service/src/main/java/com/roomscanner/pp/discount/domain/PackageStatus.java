package com.roomscanner.pp.discount.domain;

/**
 * Life cycle of a discount package: {@code DRAFT -> ACTIVE -> CANCELLED}.
 * Ending a package sets {@code CANCELLED}; the row is kept for old quotes.
 */
public enum PackageStatus {
    DRAFT,
    ACTIVE,
    CANCELLED
}
