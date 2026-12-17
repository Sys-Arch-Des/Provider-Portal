package com.roomscanner.pp.pms.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import com.roomscanner.pp.pms.model.PMSPayment;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
public interface PMSPaymentRepository extends JpaRepository<PMSPayment, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PMSPayment> findByGatewayReference(String gatewayReference);

    List<PMSPayment> findByProviderIdOrderByCreatedAtDesc(UUID providerId);
}
