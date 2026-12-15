package com.roomscanner.pp.discount.service;

import com.roomscanner.pp.discount.domain.DiscountPackage;
import com.roomscanner.pp.discount.domain.PackageStatus;
import com.roomscanner.pp.discount.domain.RoomPolicy;
import com.roomscanner.pp.discount.repository.DiscountPackageRepository;
import com.roomscanner.pp.discount.repository.RoomPolicyRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Discount packages and room policies of one provider (PP-DISCOUNT-S01, S02).
 * Every method takes the provider from the request identity, never from the body.
 */
@Service
@Transactional
public class DiscountService {

    private final DiscountPackageRepository packages;
    private final RoomPolicyRepository policies;
    private final Clock clock;

    public DiscountService(DiscountPackageRepository packages, RoomPolicyRepository policies, Clock clock) {
        this.packages = packages;
        this.policies = policies;
        this.clock = clock;
    }

    // ---- Packages ----

    @Transactional(readOnly = true)
    public List<DiscountPackage> listPackages(UUID providerId) {
        return packages.findByProviderIdOrderByCreatedAtDesc(providerId);
    }

    @Transactional(readOnly = true)
    public DiscountPackage getPackage(UUID providerId, UUID packageId) {
        return ownedPackage(providerId, packageId);
    }

    /** Create a package. {@code draft = true} saves it without starting it. */
    public DiscountPackage createPackage(UUID providerId, String name, BigDecimal percent, boolean draft) {
        PackageStatus initial = draft ? PackageStatus.DRAFT : PackageStatus.ACTIVE;
        DiscountPackage created = new DiscountPackage(
                UUID.randomUUID(), providerId, name.trim(), percent, initial, now());
        return packages.save(created);
    }

    /** Save changes to a draft. */
    public DiscountPackage updateDraft(UUID providerId, UUID packageId, String name, BigDecimal percent) {
        DiscountPackage pkg = ownedPackage(providerId, packageId);
        if (pkg.getStatus() != PackageStatus.DRAFT) {
            throw DiscountException.conflict("PACKAGE_NOT_DRAFT", "Only a draft can be edited");
        }
        pkg.updateDraft(name.trim(), percent, now());
        return pkg;
    }

    public DiscountPackage startPackage(UUID providerId, UUID packageId) {
        DiscountPackage pkg = ownedPackage(providerId, packageId);
        if (pkg.getStatus() != PackageStatus.DRAFT) {
            throw DiscountException.conflict("PACKAGE_NOT_DRAFT", "Only a draft can be started");
        }
        pkg.start(now());
        return pkg;
    }

    /**
     * End a package. Rooms that used it lose it, so new quotes stop applying it.
     * The package row stays, and quotes and bookings keep the percentage they already froze.
     */
    public DiscountPackage endPackage(UUID providerId, UUID packageId) {
        DiscountPackage pkg = ownedPackage(providerId, packageId);
        if (!pkg.isActive()) {
            throw DiscountException.conflict("PACKAGE_NOT_ACTIVE", "Only an active package can be ended");
        }
        policies.deleteAll(policies.findByPackageId(packageId));
        pkg.cancel(now());
        return pkg;
    }

    // ---- Room policies ----

    @Transactional(readOnly = true)
    public List<RoomPolicy> listRoomPolicies(UUID providerId) {
        return policies.findByProviderId(providerId);
    }

    /**
     * Give a room an active package of the same provider. A room has at most one package,
     * so this replaces the package it had before.
     */
    public RoomPolicy assignPackage(UUID providerId, UUID roomId, UUID packageId) {
        DiscountPackage pkg = ownedPackage(providerId, packageId);
        if (!pkg.isActive()) {
            throw DiscountException.conflict("PACKAGE_NOT_ACTIVE", "Only an active package can be given to a room");
        }
        Optional<RoomPolicy> existing = policies.findById(roomId);
        if (existing.isPresent() && !existing.get().getProviderId().equals(providerId)) {
            throw DiscountException.forbidden("This room belongs to another provider");
        }
        return policies.save(new RoomPolicy(roomId, packageId, providerId, now()));
    }

    /** Remove the package from a room. */
    public void unassignPackage(UUID providerId, UUID roomId) {
        RoomPolicy policy = policies.findById(roomId)
                .orElseThrow(() -> DiscountException.notFound("This room has no package"));
        if (!policy.getProviderId().equals(providerId)) {
            throw DiscountException.forbidden("This room belongs to another provider");
        }
        policies.delete(policy);
    }

    // ---- Helpers ----

    /** 404 if the package doesn't exist, 403 if it belongs to another provider. */
    private DiscountPackage ownedPackage(UUID providerId, UUID packageId) {
        DiscountPackage pkg = packages.findById(packageId)
                .orElseThrow(() -> DiscountException.notFound("Package not found"));
        if (!pkg.belongsTo(providerId)) {
            throw DiscountException.forbidden("This package belongs to another provider");
        }
        return pkg;
    }

    private Instant now() {
        return clock.instant();
    }
}
