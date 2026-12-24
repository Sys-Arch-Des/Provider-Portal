package com.roomscanner.pp.discount.repository;

import com.roomscanner.pp.discount.domain.DiscountPackage;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DiscountPackageRepository extends JpaRepository<DiscountPackage, UUID> {

    List<DiscountPackage> findByProviderIdOrderByCreatedAtDesc(UUID providerId);

    /**
     * Reads the package with a row lock ({@code SELECT ... FOR UPDATE}) until the transaction ends, so edit, start,
     * end and assign on the same package run one after the other and never undo each other.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from DiscountPackage p where p.packageId = :packageId")
    Optional<DiscountPackage> findByIdForUpdate(@Param("packageId") UUID packageId);
}
