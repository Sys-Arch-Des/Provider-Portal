package com.roomscanner.pp.room.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.room.RoomServiceTestSupport;
import com.roomscanner.pp.room.image.CraftedJpegs;
import com.roomscanner.pp.room.image.ImageProcessingBusyException;
import com.roomscanner.pp.room.image.ImageProcessor;
import com.roomscanner.pp.room.image.InMemoryImageStorage;
import com.roomscanner.pp.room.outbox.RoomEventOutbox;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.MultiValueMap;

/** PP-ROOM-S05: uploading and removing room images, with the room's version and room.upserted event. */
class RoomImagesApiTest extends RoomServiceTestSupport {

    @Autowired
    private InMemoryImageStorage storage;

    @MockitoSpyBean
    private ImageProcessor processor;

    @MockitoSpyBean
    private RoomEventOutbox outbox;

    @AfterEach
    void storageUp() {
        storage.down = false;
        storage.files.clear();
    }

    @Test
    void anUploadIsStoredAsWebpAndShownWithTheRoom() throws IOException {
        String room = createRoom();

        ResponseEntity<JsonNode> response = upload(alice, room, jpeg(3200, 2000), "bed.jpg");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode image = response.getBody().get("images").get(0);
        String imageId = image.get("imageId").asText();
        String key = "rooms/" + room + "/" + imageId + ".webp";
        assertThat(image.get("url").asText()).isEqualTo("http://images.test/room-images/" + key);
        assertThat(image.get("thumbUrl").asText())
                .isEqualTo("http://images.test/room-images/rooms/" + room + "/" + imageId + "-thumb.webp");
        assertThat(image.get("sortOrder").asInt()).isZero();
        assertThat(response.getBody().get("version").asLong()).isEqualTo(2);

        assertThat(storage.files).containsOnlyKeys(key, key.replace(".webp", "-thumb.webp"));
        assertThat(new String(storage.files.get(key), 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
        assertThat(shard("VN").queryForMap("SELECT width_px, height_px FROM room_image"))
                .containsEntry("width_px", 1600).containsEntry("height_px", 1000);
        assertThat(get(alice, "/api/v1/rooms/" + room).getBody().get("images").get(0).get("imageId").asText())
                .isEqualTo(imageId);
    }

    @Test
    void eachChangePublishesTheRoomWithItsImages() throws IOException {
        String room = createRoom();

        upload(alice, room, png(), "lamp.png");

        String payload = shard("VN").queryForObject("""
                SELECT payload::text FROM outbox_event WHERE event_type = 'room.upserted'
                ORDER BY created_at DESC LIMIT 1""", String.class);
        assertThat(payload).contains("\"sourceVersion\": 2", "-thumb.webp");
        assertThat(shard("VN").queryForObject(
                "SELECT count(*) FROM outbox_event WHERE event_type = 'room.upserted'", Integer.class)).isEqualTo(2);
    }

    @Test
    void imagesKeepTheirOrderAndRemovingTheCoverMovesTheNextOneUp() throws IOException {
        String room = createRoom();
        String first = upload(alice, room, png(), "a.png").getBody().get("images").get(0).get("imageId").asText();
        JsonNode both = upload(alice, room, png(), "b.png").getBody().get("images");
        assertThat(both).hasSize(2);
        String second = both.get(1).get("imageId").asText();
        assertThat(both.get(1).get("sortOrder").asInt()).isEqualTo(1);

        ResponseEntity<JsonNode> response = remove(alice, room, first);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode left = response.getBody().get("images");
        assertThat(left).hasSize(1);
        assertThat(left.get(0).get("imageId").asText()).isEqualTo(second);
        assertThat(left.get(0).get("sortOrder").asInt()).isZero();
        assertThat(response.getBody().get("version").asLong()).isEqualTo(4);
        assertThat(storage.files.keySet()).noneMatch(k -> k.contains(first)).hasSize(2);
    }

    /** Two people change the photos at once. Two photos with the same position would have no fixed order. */
    @Test
    void aPhotoAddedWhileAnotherIsRemovedGetsTheNextPosition() throws Exception {
        String room = createRoom();
        String first = upload(alice, room, png(), "a.png").getBody().get("images").get(0).get("imageId").asText();
        upload(alice, room, png(), "b.png");
        byte[] photo = png();
        var adding = new CompletableFuture<ResponseEntity<JsonNode>>();
        doAnswer(call -> {
            // The first photo is removed, but that is not committed yet.
            adding.completeAsync(() -> upload(alice, room, photo, "c.png"));
            awaitBlockedTransaction("VN");
            return call.callRealMethod();
        }).doCallRealMethod().when(outbox).roomUpserted(any(), any(), any());

        assertThat(remove(alice, room, first).getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<JsonNode> added = adding.get(20, TimeUnit.SECONDS);
        assertThat(added.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(added.getBody().get("images").findValues("sortOrder")).extracting(JsonNode::asInt)
                .containsExactly(0, 1);
    }

    @Test
    void aFileThatIsNotAnImageIsRefusedAndNothingIsSaved() {
        String room = createRoom();

        ResponseEntity<JsonNode> response = upload(alice, room,
                "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(StandardCharsets.UTF_8), "fake.png");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(errorCode(response)).isEqualTo("VALIDATION_ERROR");
        assertThat(storage.files).isEmpty();
        assertThat(count("VN", "room_image")).isZero();
    }

    @Test
    void aJpegThatIsSlowToDecodeIsRefusedAndNothingIsSaved() throws IOException {
        String room = createRoom();
        byte[] jpeg = CraftedJpegs.progressive(ImageIO.read(new ByteArrayInputStream(jpeg(600, 400))));

        for (byte[] slow : List.of(CraftedJpegs.repeatLastScan(jpeg, 20),
                CraftedJpegs.withEmptySegments(jpeg, 0xE2, 1_001))) {
            assertThat(ImageIO.read(new ByteArrayInputStream(slow))).isNotNull();

            ResponseEntity<JsonNode> response = upload(alice, room, slow, "slow.jpg");

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(errorCode(response)).isEqualTo("VALIDATION_ERROR");
            assertThat(response.getBody().at("/error/message").asText()).startsWith("The image could not be read");
        }
        assertThat(storage.files).isEmpty();
        assertThat(count("VN", "room_image")).isZero();
        assertThat(get(alice, "/api/v1/rooms/" + room).getBody().get("version").asLong()).isEqualTo(1);
    }

    @Test
    void aRoomCanHaveTenImages() throws IOException {
        String room = createRoom();
        for (int i = 0; i < 10; i++) {
            assertThat(upload(alice, room, png(), "p.png").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        }

        ResponseEntity<JsonNode> response = upload(alice, room, png(), "eleventh.png");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(errorCode(response)).isEqualTo("IMAGE_LIMIT_REACHED");
        assertThat(count("VN", "room_image")).isEqualTo(10);
    }

    @Test
    void whenStorageIsDownNothingIsSavedAndTheUploadCanBeRetried() throws IOException {
        String room = createRoom();
        storage.down = true;

        ResponseEntity<JsonNode> response = upload(alice, room, png(), "p.png");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().at("/error/retryable").asBoolean()).isTrue();
        assertThat(count("VN", "room_image")).isZero();
        assertThat(get(alice, "/api/v1/rooms/" + room).getBody().get("version").asLong()).isEqualTo(1);
    }

    @Test
    void whenImageProcessingIsBusyTheUploadGets503WithRetryAfter() throws IOException {
        String room = createRoom();
        doThrow(new ImageProcessingBusyException()).when(processor).process(any());

        ResponseEntity<JsonNode> response = upload(alice, room, png(), "p.png");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(response.getBody().at("/error/retryable").asBoolean()).isTrue();
        assertThat(storage.files).isEmpty();
        assertThat(count("VN", "room_image")).isZero();
    }

    @Test
    void onlyTheOwnerCanChangeTheImages() throws IOException {
        String room = createRoom();
        String imageId = upload(alice, room, png(), "p.png").getBody().get("images").get(0).get("imageId").asText();

        assertThat(upload(bob, room, png(), "p.png").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(remove(bob, room, imageId).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(upload(alice, UUID.randomUUID().toString(), png(), "p.png").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(remove(alice, room, UUID.randomUUID().toString()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(count("VN", "room_image")).isEqualTo(1);
    }

    @Test
    void anUploadWithoutAFileIsABadRequest() {
        String room = createRoom();
        HttpHeaders headers = providerHeaders(alice);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("other", "x");

        ResponseEntity<JsonNode> response = rest.exchange("/api/v1/rooms/" + room + "/images", HttpMethod.POST,
                new HttpEntity<>(body, headers), JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private String createRoom() {
        String branch = createBranch(alice, "hcmc");
        return post(alice, "/api/v1/branches/" + branch + "/rooms", room()).getBody().get("roomId").asText();
    }

    private ResponseEntity<JsonNode> upload(UUID provider, String room, byte[] bytes, String filename) {
        HttpHeaders headers = providerHeaders(provider);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        });
        return rest.exchange("/api/v1/rooms/" + room + "/images", HttpMethod.POST, new HttpEntity<>(body, headers),
                JsonNode.class);
    }

    private ResponseEntity<JsonNode> remove(UUID provider, String room, String imageId) {
        return rest.exchange("/api/v1/rooms/" + room + "/images/" + imageId, HttpMethod.DELETE,
                new HttpEntity<>(providerHeaders(provider)), JsonNode.class);
    }

    private static HttpHeaders providerHeaders(UUID provider) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Provider-Id", provider.toString());
        return headers;
    }

    private static byte[] jpeg(int width, int height) throws IOException {
        return encode(width, height, "jpg");
    }

    private static byte[] png() throws IOException {
        return encode(40, 30, "png");
    }

    private static byte[] encode(int width, int height, String format) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0x5f9fd8));
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }
}
