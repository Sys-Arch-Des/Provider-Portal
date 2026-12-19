package com.roomscanner.pp.room.listing;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface RoomImageRepository extends JpaRepository<RoomImage, UUID> {

    List<RoomImage> findByRoomIdOrderBySortOrder(UUID roomId);

    long countByRoomId(UUID roomId);
}
