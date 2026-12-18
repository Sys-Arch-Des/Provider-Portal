package com.roomscanner.pp.room.listing;

import com.roomscanner.pp.room.web.ProviderHeader;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class RoomController {

    private final RoomService service;

    RoomController(RoomService service) {
        this.service = service;
    }

    @PostMapping("/branches/{branchId}/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    RoomView create(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID branchId,
                    @Valid @RequestBody RoomRequest body) {
        return service.create(providerId, branchId, body);
    }

    @GetMapping("/branches/{branchId}/rooms")
    List<RoomView> list(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID branchId) {
        return service.list(providerId, branchId);
    }

    @GetMapping("/rooms/{roomId}")
    RoomView get(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID roomId) {
        return service.get(providerId, roomId);
    }
}
