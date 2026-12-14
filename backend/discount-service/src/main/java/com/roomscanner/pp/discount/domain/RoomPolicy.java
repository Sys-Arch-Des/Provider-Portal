package com.roomscanner.pp.discount.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * The package a room uses. room_id is the primary key, so a room has at most one package.
 * (package_id, provider_id) is a composite FK to discount_package, so a room can only use
 * a package of the same provider.
 */
@Entity
@Table(name = "room_policy")
public class RoomPolicy {

    /** Copied ID from the Room Service (no cross-service FK, BE-U03). */
    @Id
    @Column(name = "room_id", columnDefinition = "text")
    private String roomId;

    @Column(name = "package_id", nullable = false, columnDefinition = "uuid")
    private UUID packageId;

    @Column(name = "provider_id", nullable = false, columnDefinition = "text")
    private String providerId;

    @Column(name = "assigned_at", nullable = false, columnDefinition = "timestamptz")
    private Instant assignedAt;

    protected RoomPolicy() {
        // for JPA
    }

    public RoomPolicy(String roomId, UUID packageId, String providerId, Instant assignedAt) {
        this.roomId = roomId;
        this.packageId = packageId;
        this.providerId = providerId;
        this.assignedAt = assignedAt;
    }

    public String getRoomId() {
        return roomId;
    }

    public UUID getPackageId() {
        return packageId;
    }

    public String getProviderId() {
        return providerId;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }
}
