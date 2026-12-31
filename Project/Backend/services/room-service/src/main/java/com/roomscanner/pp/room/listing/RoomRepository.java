package com.roomscanner.pp.room.listing;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface RoomRepository extends JpaRepository<Room, UUID> {

    List<Room> findByBranchIdOrderByCreatedAtDesc(UUID branchId);

    /**
     * Locks the room for the rest of the transaction; empty when it is gone. It does not load the room, so a later
     * read sees its latest version and images.
     */
    @Query(value = "SELECT 1 FROM room WHERE room_id = :roomId FOR UPDATE", nativeQuery = true)
    Optional<Integer> lock(UUID roomId);
}
