package com.roomscanner.pp.pms.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "pms_subscription")
public class PMSSubscription {
    @Id
    @Column(name = "subscription_id", nullable = false)
    private UUID subscriptionId;

    @Column(name = "provider_id", nullable = false)
    private UUID providerId;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "payment_id", nullable = false, unique = true)
    private PMSPayment payment;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "status", nullable = false, columnDefinition = "sub_status")
    private SubscriptionStatus status;

    @Column(name = "period_start", nullable = false)
    private LocalDate periodStart;

    @Column(name = "period_end", nullable = false)
    private LocalDate periodEnd;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public PMSSubscription(UUID subscriptionId, UUID providerId, PMSPayment payment, SubscriptionStatus status,
            LocalDate periodStart, LocalDate periodEnd, Instant createdAt, Instant updatedAt) {
        this.subscriptionId = subscriptionId;
        this.providerId = providerId;
        this.payment = payment;
        this.status = status;
        this.periodStart = periodStart;
        this.periodEnd = periodEnd;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }
    protected PMSSubscription() {
        // for JPA
    }
    public UUID getSubscriptionId() { return subscriptionId; }
    public UUID getProviderId() { return providerId; }
    public PMSPayment getPayment() { return payment; }
    public SubscriptionStatus getStatus() { return status; }
    public LocalDate getPeriodStart() { return periodStart; }
    public LocalDate getPeriodEnd() { return periodEnd; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void setStatus(SubscriptionStatus status) { this.status = status; }
    public void setPeriodEnd(LocalDate periodEnd) { this.periodEnd = periodEnd; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
