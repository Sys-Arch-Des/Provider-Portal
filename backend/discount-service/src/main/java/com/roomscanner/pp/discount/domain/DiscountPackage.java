package com.roomscanner.pp.discount.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** A Premium discount package of one provider (PP-DISCOUNT-S01). */
@Entity
@Table(name = "discount_package")
public class DiscountPackage {

    @Id
    @Column(name = "package_id", columnDefinition = "uuid")
    private UUID packageId;

    @Column(name = "provider_id", nullable = false, columnDefinition = "text")
    private String providerId;

    @Column(name = "name", nullable = false, length = 100, columnDefinition = "varchar(100)")
    private String name;

    /** More than 0 and at most 100. */
    @Column(name = "discount_percent", nullable = false, columnDefinition = "numeric(5,2)")
    private BigDecimal discountPercent;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private PackageStatus status;

    @Column(name = "created_at", nullable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, columnDefinition = "timestamptz")
    private Instant updatedAt;

    @Column(name = "cancelled_at", columnDefinition = "timestamptz")
    private Instant cancelledAt;

    protected DiscountPackage() {
        // for JPA
    }

    public DiscountPackage(UUID packageId, String providerId, String name, BigDecimal discountPercent, Instant now) {
        this.packageId = packageId;
        this.providerId = providerId;
        this.name = name;
        this.discountPercent = discountPercent;
        this.status = PackageStatus.ACTIVE;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void cancel(Instant now) {
        this.status = PackageStatus.CANCELLED;
        this.cancelledAt = now;
        this.updatedAt = now;
    }

    public UUID getPackageId() {
        return packageId;
    }

    public String getProviderId() {
        return providerId;
    }

    public String getName() {
        return name;
    }

    public BigDecimal getDiscountPercent() {
        return discountPercent;
    }

    public PackageStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }
}
