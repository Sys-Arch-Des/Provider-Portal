package com.roomscanner.pp.pms.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import com.roomscanner.pp.pms.model.PMSSubscription;
import com.roomscanner.pp.pms.model.SubscriptionStatus;

public interface PMSSubscriptionRepository extends JpaRepository<PMSSubscription, UUID> {
    List<PMSSubscription> findByProviderIdAndStatusAndPeriodEndGreaterThanEqualOrderByPeriodEndDesc(
            UUID providerId, SubscriptionStatus status, LocalDate today);

    List<PMSSubscription> findByProviderIdOrderByPeriodStartDesc(UUID providerId);

    Optional<PMSSubscription> findByPayment_PaymentId(UUID paymentId);

    @Modifying
    @Query("""
            update PmsSubscription s
               set s.status = com.example.pms.model.SubscriptionStatus.EXPIRED,
                   s.updatedAt = :now
             where s.status = com.example.pms.model.SubscriptionStatus.ACTIVE
               and s.periodEnd < :today
            """)
    int expireLapsed(@Param("today") LocalDate today, @Param("now") Instant now);
}

