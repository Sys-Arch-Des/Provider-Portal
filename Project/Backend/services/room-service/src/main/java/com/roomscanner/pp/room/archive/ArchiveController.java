package com.roomscanner.pp.room.archive;

import com.roomscanner.pp.room.web.ProviderHeader;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Archives a room. Archived rooms are read-only: listed under their property, and one at a time for "View details". */
@RestController
@RequestMapping("/api/v1")
class ArchiveController {

    /** @param reason shown with the archived room; optional */
    record ArchiveRequest(@Size(max = 300) String reason) {
    }

    private final ArchiveService service;
    private final RoomArchiver archiver;

    ArchiveController(ArchiveService service, RoomArchiver archiver) {
        this.service = service;
        this.archiver = archiver;
    }

    @PostMapping("/rooms/{roomId}/archive")
    ArchivedRoomDetail archive(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID roomId,
                               @Valid @RequestBody(required = false) ArchiveRequest body) {
        return archiver.archive(providerId, roomId, body == null ? null : body.reason());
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
