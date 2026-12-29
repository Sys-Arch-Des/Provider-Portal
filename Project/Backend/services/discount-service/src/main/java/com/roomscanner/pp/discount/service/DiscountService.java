package com.roomscanner.pp.discount.service;

import com.roomscanner.pp.discount.domain.DiscountPackage;
import com.roomscanner.pp.discount.domain.PackageStatus;
import com.roomscanner.pp.discount.domain.RoomPolicy;
import com.roomscanner.pp.discount.messaging.DiscountQuote;
import com.roomscanner.pp.discount.repository.DiscountPackageRepository;
import com.roomscanner.pp.discount.repository.RoomPolicyRepository;
import com.roomscanner.pp.discount.room.RoomOwners;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Discount packages and room policies of one provider (PP-DISCOUNT-S01, S02).
 * Every method takes the provider from the request identity, never from the body.
 *
 * <p>Concurrency: every change to a package, and every assign that uses it, first locks the package row
 * ({@link DiscountPackageRepository#findByIdForUpdate}). So an edit and a start, or an end and an assign, on the
 * same package run one after the other: the second one sees the new status and gets 409 instead of undoing the
 * first. Assigning a room is one {@code INSERT ... ON CONFLICT} statement, so two assigns at the same time never
 * give a duplicate-key 500 or overwrite another provider's room. Removing a room's package is one
 * {@code DELETE ... WHERE room_id AND provider_id}, so two removals at the same time give 204 and 404.
 */
@Service
@Transactional
public class DiscountService {

    private final DiscountPackageRepository packages;
    private final RoomPolicyRepository policies;
    private final RoomOwners rooms;
    private final Clock clock;

    public DiscountService(DiscountPackageRepository packages, RoomPolicyRepository policies, RoomOwners rooms,
                           Clock clock) {
        this.packages = packages;
        this.policies = policies;
        this.rooms = rooms;
        this.clock = clock;
    }

    // ---- Packages ----

    @Transactional(readOnly = true)
    public List<DiscountPackage> listPackages(UUID providerId) {
        return packages.findByProviderIdOrderByCreatedAtDesc(providerId);
    }

    @Transactional(readOnly = true)
    public DiscountPackage getPackage(UUID providerId, UUID packageId) {
        return owned(providerId, packages.findById(packageId).orElse(null));
    }

    /** Create a package. {@code draft = true} saves it without starting it. */
    public DiscountPackage createPackage(UUID providerId, String name, BigDecimal percent, boolean draft) {
        PackageStatus initial = draft ? PackageStatus.DRAFT : PackageStatus.ACTIVE;
        DiscountPackage created = new DiscountPackage(
                UUID.randomUUID(), providerId, name.trim(), percent, initial, now());
        return packages.save(created);
    }

    /** Save changes to a draft. The entity refuses any other status (409 PACKAGE_NOT_DRAFT). */
    public DiscountPackage updateDraft(UUID providerId, UUID packageId, String name, BigDecimal percent) {
        DiscountPackage pkg = lockOwnedPackage(providerId, packageId);
        pkg.updateDraft(name.trim(), percent, now());
        return pkg;
    }

    /** DRAFT to ACTIVE. The entity refuses any other status (409 PACKAGE_NOT_DRAFT). */
    public DiscountPackage startPackage(UUID providerId, UUID packageId) {
        DiscountPackage pkg = lockOwnedPackage(providerId, packageId);
        pkg.start(now());
        return pkg;
    }

    /**
     * End a package (ACTIVE to CANCELLED). Rooms that used it lose it, so new quotes stop applying it.
     * The package row stays, and quotes and bookings keep the percentage they already froze.
     */
    public DiscountPackage endPackage(UUID providerId, UUID packageId) {
        DiscountPackage pkg = lockOwnedPackage(providerId, packageId);
        pkg.cancel(now());
        policies.deleteByPackageId(packageId);
        return pkg;
    }

    // ---- Room policies ----

    @Transactional(readOnly = true)
    public List<RoomPolicy> listRoomPolicies(UUID providerId) {
        return policies.findByProviderId(providerId);
    }

    /**
     * Give one of the provider's own rooms an active package of the same provider. A room has at most one package,
     * so this replaces the package it had before. The owner comes from the Room Service's room events (#106):
     * 404 while no event has arrived for the room, 403 if it is another provider's room, even when it has no
     * package yet, and 409 ROOM_ARCHIVED for an archived room (#201).
     */
    public RoomPolicy assignPackage(UUID providerId, UUID roomId, UUID packageId) {
        DiscountPackage pkg = lockOwnedPackage(providerId, packageId);
        if (!pkg.isActive()) {
            throw DiscountException.conflict("PACKAGE_NOT_ACTIVE", "Only an active package can be given to a room");
        }
        UUID owner = rooms.lockOwnerOf(roomId)
                .orElseThrow(() -> DiscountException.notFound("Room not found"));
        if (!owner.equals(providerId)) {
            throw DiscountException.forbidden("This room belongs to another provider");
        }
        if (rooms.isArchived(roomId)) {
            throw DiscountException.conflict("ROOM_ARCHIVED", "An archived room can't get a package");
        }
        int changed = policies.upsertForProvider(roomId, packageId, providerId, now());
        if (changed == 0) {
            throw DiscountException.forbidden("This room belongs to another provider");
        }
        return policies.findById(roomId).orElseThrow();
    }

    /**
     * Remove the package from a room. The delete checks the provider in the same statement, so a double click gives
     * {@code 204} then {@code 404} instead of a lock error. Another provider's room (room events, #106) is 403 at
     * once. If nothing was removed, the reason decides the status: 403 if another provider's policy is on the room,
     * otherwise 404.
     */
    public void unassignPackage(UUID providerId, UUID roomId) {
        if (rooms.ownerOf(roomId).filter(owner -> !owner.equals(providerId)).isPresent()) {
            throw DiscountException.forbidden("This room belongs to another provider");
        }
        if (policies.deleteForProvider(roomId, providerId) == 0) {
            if (policies.existsById(roomId)) {
                throw DiscountException.forbidden("This room belongs to another provider");
            }
            throw DiscountException.notFound("This room has no package");
        }
    }

    // ---- Quote lookup (Kafka, PP-08) ----

    /**
     * The package and percentage Booking freezes into a quote for this room. No discount when the room has no
     * package, when its package is not ACTIVE, or when the room's policy or the room itself (room events, #106)
     * belongs to another provider than the one Booking quotes for: one provider's percentage is never applied to
     * another provider's room.
     * Premium eligibility (CP-04) and the amounts are Booking's job.
     */
    @Transactional(readOnly = true)
    public DiscountQuote quoteDiscount(UUID providerId, UUID roomId) {
        boolean ownRoom = rooms.ownerOf(roomId).filter(providerId::equals).isPresent();
        return policies.findById(roomId)
                .filter(policy -> ownRoom && policy.getProviderId().equals(providerId))
                .flatMap(policy -> packages.findById(policy.getPackageId()))
                .filter(DiscountPackage::isActive)
                .map(pkg -> new DiscountQuote(roomId, providerId, pkg.getPackageId(), pkg.getDiscountPercent()))
                .orElseGet(() -> DiscountQuote.none(roomId, providerId));
    }

    // ---- Helpers ----

    /** Reads the package with a row lock: 404 if it doesn't exist, 403 if it belongs to another provider. */
    private DiscountPackage lockOwnedPackage(UUID providerId, UUID packageId) {
        return owned(providerId, packages.findByIdForUpdate(packageId).orElse(null));
    }

    private static DiscountPackage owned(UUID providerId, DiscountPackage pkg) {
        if (pkg == null) {
            throw DiscountException.notFound("Package not found");
        }
        if (!pkg.belongsTo(providerId)) {
            throw DiscountException.forbidden("This package belongs to another provider");
        }
        return pkg;
    }

    private Instant now() {
        return clock.instant();
    }
}
