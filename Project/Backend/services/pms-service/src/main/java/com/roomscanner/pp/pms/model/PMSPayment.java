package com.roomscanner.pp.pms.model;



import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcType;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.hibernate.type.descriptor.jdbc.CharJdbcType;

@Entity
@Table(name = "pms_payment")
public class PMSPayment {

    @Id
    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Column(name = "provider_id", nullable = false)
    private UUID providerId;

    @Column(name = "amount", nullable = false)
    private long amount;

    @JdbcType(CharJdbcType.class)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "gateway_reference", nullable = false, unique = true)
    private String gatewayReference;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    @Column(name = "status", nullable = false, columnDefinition = "pms_pay_status")
    private PaymentStatus status;

    @Column(name = "failure_code")
    private String failureCode;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "paid_at")
    private Instant paidAt;

    protected PMSPayment() {
        // for JPA
    }

    public PMSPayment(UUID paymentId, UUID providerId, long amount, String currency,
                      String gatewayReference, PaymentStatus status, Instant createdAt) {
        this.paymentId = paymentId;
        this.providerId = providerId;
        this.amount = amount;
        this.currency = currency;
        this.gatewayReference = gatewayReference;
        this.status = status;
        this.createdAt = createdAt;
    }

    public UUID getPaymentId() { return paymentId; }
    public UUID getProviderId() { return providerId; }
    public long getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public String getGatewayReference() { return gatewayReference; }
    public PaymentStatus getStatus() { return status; }
    public String getFailureCode() { return failureCode; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getPaidAt() { return paidAt; }

    public void setStatus(PaymentStatus status) { this.status = status; }
    public void setFailureCode(String failureCode) { this.failureCode = failureCode; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }
}
