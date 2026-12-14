package com.roomscanner.pp.discount.repository;

import com.roomscanner.pp.discount.domain.DiscountPackage;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DiscountPackageRepository extends JpaRepository<DiscountPackage, UUID> {

    List<DiscountPackage> findByProviderIdOrderByCreatedAtDesc(String providerId);
}
