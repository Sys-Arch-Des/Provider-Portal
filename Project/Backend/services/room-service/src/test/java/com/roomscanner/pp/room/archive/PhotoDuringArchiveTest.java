package com.roomscanner.pp.room.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.room.RoomServiceTestSupport;
import com.roomscanner.pp.room.image.ImageProcessor;
import com.roomscanner.pp.room.listing.RoomImageService;
import com.roomscanner.pp.room.web.RoomServiceException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** A photo that is still processed when its room moves to the archive. */
class PhotoDuringArchiveTest extends RoomServiceTestSupport {

    @Autowired
    private RoomImageService photos;
    @MockitoSpyBean
    private ImageProcessor processor;
    @MockitoBean
    private BookingCheck bookings;

    @Test
    void thePhotoIsRefusedAsForARoomThatIsGone() throws Exception {
        when(bookings.ask(any(), anyLong())).thenAnswer(call ->
                new BookingCheck.Answer(call.getArgument(0), call.getArgument(1), true, 0, 0));
        String branch = createBranch(alice, "hcmc");
        UUID room = UUID.fromString(post(alice, "/api/v1/branches/" + branch + "/rooms", room()).getBody()
                .get("roomId").asText());
        doAnswer(call -> {
            Object processed = call.callRealMethod();
            JsonNode archived = post(alice, "/api/v1/rooms/" + room + "/archive", null).getBody();
            assertThat(archived.has("archivedAt")).isTrue();
            return processed;
        }).when(processor).process(any());

        assertThat(catchThrowableOfType(RoomServiceException.class,
                () -> photos.add(alice, room, png())).getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(count("VN", "room_image")).isZero();
        assertThat(count("VN", "room_archive")).isEqualTo(1);
    }

    private static byte[] png() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB),
                "png", out);
        return out.toByteArray();
    }
}
