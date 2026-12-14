package com.roomscanner.pp.discount.repository;

import com.roomscanner.pp.discount.domain.RoomPolicy;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RoomPolicyRepository extends JpaRepository<RoomPolicy, String> {

    List<RoomPolicy> findByProviderId(String providerId);
}
