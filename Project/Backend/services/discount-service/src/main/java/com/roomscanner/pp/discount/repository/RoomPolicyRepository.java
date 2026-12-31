package com.roomscanner.pp.discount.repository;

import com.roomscanner.pp.discount.domain.RoomPolicy;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoomPolicyRepository extends JpaRepository<RoomPolicy, UUID> {

    List<RoomPolicy> findByProviderId(UUID providerId);

    List<RoomPolicy> findByPackageId(UUID packageId);

    /**
     * Gives a room a package in one statement. A new room is inserted; a room of the same provider gets the new
     * package; a room of another provider is left alone and 0 is returned. Two calls at the same time can't both
     * insert, so there is no duplicate-key error and no overwrite of another provider's row.
     */
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            INSERT INTO room_policy (room_id, package_id, provider_id, assigned_at)
            VALUES (:roomId, :packageId, :providerId, :assignedAt)
            ON CONFLICT (room_id) DO UPDATE
                SET package_id = EXCLUDED.package_id, assigned_at = EXCLUDED.assigned_at
                WHERE room_policy.provider_id = EXCLUDED.provider_id
            """)
    int upsertForProvider(@Param("roomId") UUID roomId, @Param("packageId") UUID packageId,
                          @Param("providerId") UUID providerId, @Param("assignedAt") Instant assignedAt);

    /**
     * Removes a room's package only if the room belongs to this provider, in one statement. Returns 0 if there was
     * nothing of this provider's to remove, so two removals at the same time give one 1 and one 0, never an error.
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from RoomPolicy r where r.roomId = :roomId and r.providerId = :providerId")
    int deleteForProvider(@Param("roomId") UUID roomId, @Param("providerId") UUID providerId);

    /**
     * Removes a package that another provider put on this room; used when a room event moves the room to
     * {@code providerId} (#106), so one provider's percentage is never left on another provider's room.
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from RoomPolicy r where r.roomId = :roomId and r.providerId <> :providerId")
    int deleteForOtherProviders(@Param("roomId") UUID roomId, @Param("providerId") UUID providerId);

    /** Removes the package from an archived room, whoever put it there (#201). */
    @Modifying(flushAutomatically = true)
    @Query("delete from RoomPolicy r where r.roomId = :roomId")
    int deleteByRoomId(@Param("roomId") UUID roomId);

    /** Removes the package from all its rooms; used when the package ends. */
    @Modifying(flushAutomatically = true)
    @Query("delete from RoomPolicy r where r.packageId = :packageId")
    int deleteByPackageId(@Param("packageId") UUID packageId);
}
