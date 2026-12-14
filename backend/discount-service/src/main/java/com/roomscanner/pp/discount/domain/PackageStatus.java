package com.roomscanner.pp.discount.domain;

/** Cancelling a package changes its status; the row is kept for old quotes. */
public enum PackageStatus {
    ACTIVE,
    CANCELLED
}
