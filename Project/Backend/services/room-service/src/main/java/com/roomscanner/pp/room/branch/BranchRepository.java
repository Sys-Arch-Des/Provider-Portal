package com.roomscanner.pp.room.branch;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface BranchRepository extends JpaRepository<Branch, UUID> {

    List<Branch> findByProviderId(UUID providerId);

    /** A branch needs its provider's snapshot row. Adds an empty one until the first profile event fills it. */
    @Modifying
    @Query(nativeQuery = true,
            value = "INSERT INTO provider_snapshot (provider_id) VALUES (:providerId) ON CONFLICT DO NOTHING")
    void ensureProviderSnapshot(UUID providerId);
}
