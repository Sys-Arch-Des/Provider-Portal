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

    @Column(name = "provider_id", nullable = false, columnDefinition = "uuid")
    private UUID providerId;

    @Column(name = "name", nullable = false, length = 100, columnDefinition = "varchar(100)")
    private String name;

    /** More than 0 and at most 90 (D23). An ended package may keep an older, higher percentage (V3). */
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

    /** A package that is active straight away. */
    public DiscountPackage(UUID packageId, UUID providerId, String name, BigDecimal discountPercent, Instant now) {
        this(packageId, providerId, name, discountPercent, PackageStatus.ACTIVE, now);
    }

    /** A new package, either saved as a draft or active straight away. */
    public DiscountPackage(UUID packageId, UUID providerId, String name, BigDecimal discountPercent,
                           PackageStatus initialStatus, Instant now) {
        if (initialStatus == PackageStatus.CANCELLED) {
            throw new IllegalArgumentException("A new package is DRAFT or ACTIVE");
        }
        this.packageId = packageId;
        this.providerId = providerId;
        this.name = name;
        this.discountPercent = discountPercent;
        this.status = initialStatus;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Edit a draft. Once a package has started, its name and percentage are fixed. */
    public void updateDraft(String name, BigDecimal discountPercent, Instant now) {
        requireStatus(PackageStatus.DRAFT, "PACKAGE_NOT_DRAFT", "Only a draft can be edited");
        this.name = name;
        this.discountPercent = discountPercent;
        this.updatedAt = now;
    }

    /** Start a draft: from now on rooms can use it and quotes can apply it. */
    public void start(Instant now) {
        requireStatus(PackageStatus.DRAFT, "PACKAGE_NOT_DRAFT", "Only a draft can be started");
        this.status = PackageStatus.ACTIVE;
        this.updatedAt = now;
    }

    /** End the package. The row stays, so quotes and bookings that already froze it keep their price. */
    public void cancel(Instant now) {
        requireStatus(PackageStatus.ACTIVE, "PACKAGE_NOT_ACTIVE", "Only an active package can be ended");
        this.status = PackageStatus.CANCELLED;
        this.cancelledAt = now;
        this.updatedAt = now;
    }

    public boolean isActive() {
        return status == PackageStatus.ACTIVE;
    }

    public boolean belongsTo(UUID provider) {
        return providerId.equals(provider);
    }

    /** The only status check for edit, start and end; the API turns it into 409 with {@code code}. */
    private void requireStatus(PackageStatus expected, String code, String message) {
        if (status != expected) {
            throw new PackageStateException(code, message + " (status is " + status + ")");
        }
    }

    public UUID getPackageId() {
        return packageId;
    }

    public UUID getProviderId() {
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
