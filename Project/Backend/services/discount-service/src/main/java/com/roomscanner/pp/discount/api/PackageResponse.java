package com.roomscanner.pp.discount.api;

import com.roomscanner.pp.discount.domain.DiscountPackage;
import com.roomscanner.pp.discount.domain.PackageStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PackageResponse(
        UUID packageId,
        String name,
        BigDecimal discountPercent,
        PackageStatus status,
        Instant createdAt,
        Instant updatedAt,
        Instant cancelledAt) {

    static PackageResponse from(DiscountPackage pkg) {
        return new PackageResponse(pkg.getPackageId(), pkg.getName(), pkg.getDiscountPercent(), pkg.getStatus(),
                pkg.getCreatedAt(), pkg.getUpdatedAt(), pkg.getCancelledAt());
    }
}
