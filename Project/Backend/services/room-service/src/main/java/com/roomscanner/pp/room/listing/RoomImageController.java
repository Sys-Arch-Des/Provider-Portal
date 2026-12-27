package com.roomscanner.pp.room.listing;

import com.roomscanner.pp.room.web.ProviderHeader;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Room images. Both calls answer with the whole room, so the page shows the new order and version. */
@RestController
@RequestMapping("/api/v1/rooms/{roomId}/images")
class RoomImageController {

    private final RoomImageService service;

    RoomImageController(RoomImageService service) {
        this.service = service;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    RoomView add(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID roomId,
                 @RequestPart("file") MultipartFile file) throws IOException {
        return service.add(providerId, roomId, file.getBytes());
    }

    @DeleteMapping("/{imageId}")
    RoomView remove(@RequestHeader(ProviderHeader.NAME) UUID providerId, @PathVariable UUID roomId,
                    @PathVariable UUID imageId) {
        return service.remove(providerId, roomId, imageId);
    }
}
