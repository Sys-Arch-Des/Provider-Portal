package com.roomscanner.pp.discount.repository;

import com.roomscanner.pp.discount.domain.RoomPolicy;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RoomPolicyRepository extends JpaRepository<RoomPolicy, UUID> {

    List<RoomPolicy> findByProviderId(UUID providerId);

    List<RoomPolicy> findByPackageId(UUID packageId);
}
