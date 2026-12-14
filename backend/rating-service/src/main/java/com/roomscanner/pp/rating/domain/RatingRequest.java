package com.roomscanner.pp.rating.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * One request PP sent to CP over Kafka. Saved in the database so a resend survives a restart
 * (D1: first send plus up to three resends, same correlationId, 5 s apart).
 */
@Entity
@Table(name = "rating_request")
public class RatingRequest {

    public static final int MAX_ATTEMPTS = 4;

    @Id
    @Column(name = "correlation_id", columnDefinition = "text")
    private String correlationId;

    @Column(name = "provider_id", nullable = false, columnDefinition = "text")
    private String providerId;

    @Column(name = "provider_platform", nullable = false, columnDefinition = "text")
    private String providerPlatform;

    @Enumerated(EnumType.STRING)
    @Column(name = "scope", nullable = false, columnDefinition = "text")
    private RatingScope scope;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, columnDefinition = "text")
    private RatingRequestStatus status;

    @Column(name = "attempt", nullable = false, columnDefinition = "integer")
    private int attempt;

    @Column(name = "next_retry_at", columnDefinition = "timestamptz")
    private Instant nextRetryAt;

    @Column(name = "last_error", columnDefinition = "text")
    private String lastError;

    @Column(name = "created_at", nullable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, columnDefinition = "timestamptz")
    private Instant updatedAt;

    protected RatingRequest() {
        // for JPA
    }

    public RatingRequest(String correlationId, String providerId, String providerPlatform,
                         RatingScope scope, Instant now, Instant nextRetryAt) {
        this.correlationId = correlationId;
        this.providerId = providerId;
        this.providerPlatform = providerPlatform;
        this.scope = scope;
        this.status = RatingRequestStatus.PENDING;
        this.attempt = 1;
        this.nextRetryAt = nextRetryAt;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public String getProviderId() {
        return providerId;
    }

    public String getProviderPlatform() {
        return providerPlatform;
    }

    public RatingScope getScope() {
        return scope;
    }

    public RatingRequestStatus getStatus() {
        return status;
    }

    public int getAttempt() {
        return attempt;
    }

    public Instant getNextRetryAt() {
        return nextRetryAt;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
