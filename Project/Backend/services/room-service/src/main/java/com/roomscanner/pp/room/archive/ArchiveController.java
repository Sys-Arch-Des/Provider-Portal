package com.roomscanner.pp.room.archive;

import com.roomscanner.pp.room.web.ProviderHeader;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Archived rooms, read-only: listed under their property, and one at a time for "View details". */
@RestController
@RequestMapping("/api/v1")
class ArchiveController {

    private final ArchiveService service;

    ArchiveController(ArchiveService service) {
        this.service = service;
    }

    @GetMapping("/branches/{branchId}/rooms/archived")
    List<ArchivedRoomSummary> list(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID branchId) {
        return service.list(providerId, branchId);
    }

    @GetMapping("/rooms/archived/{roomId}")
    ArchivedRoomDetail get(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID roomId) {
        return service.get(providerId, roomId);
    }
}
