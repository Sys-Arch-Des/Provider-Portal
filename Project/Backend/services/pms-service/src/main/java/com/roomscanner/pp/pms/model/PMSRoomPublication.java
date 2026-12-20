package com.roomscanner.pp.pms.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.hibernate.annotations.JdbcType;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.hibernate.type.descriptor.jdbc.CharJdbcType;

@Entity
@Table(name = "pms_room_publication")
@IdClass(PMSRoomPublication.PmsRoomPublicationId.class)
public class PMSRoomPublication {

    @Id
    @Column(name = "room_id", nullable = false)
    private UUID roomId;

    @Id
    @Column(name = "provider_id", nullable = false)
    private UUID providerId;

    @Id
    @Column(name = "subscription_id", nullable = false)
    private UUID subscriptionId;

    // Stored as a PostgreSQL text[] column; requires hypersistence-utils or
    // a custom JPA converter. Using a plain List mapping here.
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "allowed_platforms", nullable = false, columnDefinition = "text[]")
    private List<String> allowedPlatforms;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "publication_status")
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    private PublicationStatus status;

    @Column(name = "published_at", nullable = false)
    private Instant publishedAt;

    @Column(name = "withdrawn_at")
    private Instant withdrawnAt;

    protected PMSRoomPublication() {
        // for JPA
    }

    public PMSRoomPublication(UUID roomId, UUID providerId, UUID subscriptionId,
                              List<String> allowedPlatforms, PublicationStatus status,
                              Instant publishedAt) {
        this.roomId = roomId;
        this.providerId = providerId;
        this.subscriptionId = subscriptionId;
        this.allowedPlatforms = allowedPlatforms;
        this.status = status;
        this.publishedAt = publishedAt;
    }

    public UUID getRoomId() { return roomId; }
    public UUID getProviderId() { return providerId; }
    public UUID getSubscriptionId() { return subscriptionId; }
    public List<String> getAllowedPlatforms() { return allowedPlatforms; }
    public PublicationStatus getStatus() { return status; }
    public Instant getPublishedAt() { return publishedAt; }
    public Instant getWithdrawnAt() { return withdrawnAt; }

    public void setAllowedPlatforms(List<String> allowedPlatforms) { this.allowedPlatforms = allowedPlatforms; }
    public void setStatus(PublicationStatus status) { this.status = status; }
    public void setWithdrawnAt(Instant withdrawnAt) { this.withdrawnAt = withdrawnAt; }

    // Composite key class
    public static class PmsRoomPublicationId implements java.io.Serializable {
        private UUID roomId;
        private UUID providerId;
        private UUID subscriptionId;

        public PmsRoomPublicationId() {}

        public PmsRoomPublicationId(UUID roomId, UUID providerId, UUID subscriptionId) {
            this.roomId = roomId;
            this.providerId = providerId;
            this.subscriptionId = subscriptionId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof PmsRoomPublicationId that)) return false;
            return java.util.Objects.equals(roomId, that.roomId)
                && java.util.Objects.equals(providerId, that.providerId)
                && java.util.Objects.equals(subscriptionId, that.subscriptionId);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(roomId, providerId, subscriptionId);
        }
    }
}