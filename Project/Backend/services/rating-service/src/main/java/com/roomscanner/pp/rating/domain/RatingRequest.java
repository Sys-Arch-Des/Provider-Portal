package com.roomscanner.pp.rating.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * One request PP sent to CP over Kafka, logged for tracing (M2-38c). The resends themselves (D1: first send plus up
 * to three resends, same correlationId, 5 s apart) are made by pp-messaging in memory; a row still PENDING after a
 * restart was in flight when the service stopped.
 */
@Entity
@Table(name = "rating_request")
public class RatingRequest {

    public static final int MAX_ATTEMPTS = 4;

    @Id
    @Column(name = "correlation_id", columnDefinition = "uuid")
    private UUID correlationId;

    @Column(name = "provider_id", nullable = false, columnDefinition = "uuid")
    private UUID providerId;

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

    @Column(name = "sent_at", nullable = false, columnDefinition = "timestamptz")
    private Instant sentAt;

    /** Set when CP's reply arrives. */
    @Column(name = "replied_at", columnDefinition = "timestamptz")
    private Instant repliedAt;

    protected RatingRequest() {
        // for JPA
    }

    public RatingRequest(UUID correlationId, UUID providerId, String providerPlatform,
                         RatingScope scope, Instant sentAt, Instant nextRetryAt) {
        this.correlationId = correlationId;
        this.providerId = providerId;
        this.providerPlatform = providerPlatform;
        this.scope = scope;
        this.status = RatingRequestStatus.PENDING;
        this.attempt = 1;
        this.nextRetryAt = nextRetryAt;
        this.sentAt = sentAt;
    }

    /** CP replied: the request is done and no resend is due. */
    public void markReplied(Instant now) {
        this.status = RatingRequestStatus.SUCCEEDED;
        this.repliedAt = now;
        this.nextRetryAt = null;
    }

    public UUID getCorrelationId() {
        return correlationId;
    }

    public UUID getProviderId() {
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

    public Instant getSentAt() {
        return sentAt;
    }

    public Instant getRepliedAt() {
        return repliedAt;
    }
}
