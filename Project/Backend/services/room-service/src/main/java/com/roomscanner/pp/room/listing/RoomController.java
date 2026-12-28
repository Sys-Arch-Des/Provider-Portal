package com.roomscanner.pp.room.listing;

import com.roomscanner.pp.room.web.ProviderHeader;
import com.roomscanner.pp.room.web.RoomServiceException;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class RoomController {

    /** A version as a plain number or as an ETag, the same as the profile's If-Match in Account Service. */
    private static final Pattern VERSION = Pattern.compile("(?:W/)?\"?([1-9][0-9]{0,17})\"?");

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

    /** Replaces the room's details. Needs If-Match with the version the caller edited. */
    @PutMapping("/rooms/{roomId}")
    RoomView update(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID roomId,
                    @RequestHeader(value = "If-Match", required = false) String ifMatch,
                    @Valid @RequestBody RoomRequest body) {
        return service.update(providerId, roomId, version(ifMatch), body);
    }

    private static long version(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw RoomServiceException.versionRequired();
        }
        var match = VERSION.matcher(ifMatch.strip());
        if (!match.matches()) {
            throw RoomServiceException.invalid("If-Match", "must be the room's version number");
        }
        return Long.parseLong(match.group(1));
    }
}
