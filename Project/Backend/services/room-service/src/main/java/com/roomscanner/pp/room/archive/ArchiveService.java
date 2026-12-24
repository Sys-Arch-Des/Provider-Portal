package com.roomscanner.pp.room.archive;

import com.roomscanner.pp.room.branch.BranchService;
import com.roomscanner.pp.room.shard.RoomDirectory;
import com.roomscanner.pp.room.shard.RoomDirectory.Route;
import com.roomscanner.pp.room.shard.Shards;
import com.roomscanner.pp.room.web.RoomServiceException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Reads archived rooms (PP-ROOM-S04). Archiving itself is not here yet: it must first ask Booking Service that the
 * room has no active bookings, and Booking has no such check yet.
 */
@Service
public class ArchiveService {

    private final RoomDirectory directory;
    private final Shards shards;
    private final BranchService branches;
    private final ArchivedRoomRepository archive;

    ArchiveService(RoomDirectory directory, Shards shards, BranchService branches, ArchivedRoomRepository archive) {
        this.directory = directory;
        this.shards = shards;
        this.branches = branches;
        this.archive = archive;
    }

    /** The archived rooms of one of the provider's branches. 404 or 403 as for the branch itself. */
    public List<ArchivedRoomSummary> list(UUID providerId, UUID branchId) {
        Route route = branches.requireOwned(providerId, branchId);
        return shards.read(route.countryCode(), () -> archive.findByBranch(branchId));
    }

    /** One archived room: 404 if there is no archived room with this ID, 403 if another provider owns it. */
    public ArchivedRoomDetail get(UUID providerId, UUID roomId) {
        Route route = directory.findArchivedRoom(roomId).orElseThrow(ArchiveService::notFound);
        if (!route.providerId().equals(providerId)) {
            throw RoomServiceException.forbidden("This room belongs to another provider");
        }
        return shards.read(route.countryCode(), () -> archive.findById(roomId).orElseThrow(ArchiveService::notFound));
    }

    private static RoomServiceException notFound() {
        return RoomServiceException.notFound("Archived room not found");
    }
}
