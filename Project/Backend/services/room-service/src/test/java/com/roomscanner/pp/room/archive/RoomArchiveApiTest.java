package com.roomscanner.pp.room.archive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.autoconfigure.PpKafkaClients;
import com.roomscanner.pp.messaging.requestreply.EnvelopeSender;
import com.roomscanner.pp.messaging.requestreply.RequestListener;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import com.roomscanner.pp.room.RoomServiceTestSupport;
import com.roomscanner.pp.room.outbox.RoomEventOutbox;
import com.roomscanner.pp.room.shard.RoomDirectory;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** PP-ROOM-S04 over HTTP, real databases and a real Kafka. The test plays Booking Service. */
class RoomArchiveApiTest extends RoomServiceTestSupport {

    @Autowired
    private PpKafkaClients kafka;
    @Autowired
    private EnvelopeSender sender;
    @Autowired
    private EnvelopeCodec codec;
    @Autowired
    private RoomArchiver archiver;
    @Autowired
    private ObjectMapper json;
    @MockitoSpyBean
    private RoomEventOutbox outbox;
    @MockitoSpyBean
    private RoomDirectory routes;

    private final List<JsonNode> asked = new CopyOnWriteArrayList<>();
    private volatile Function<JsonNode, Reply<?>> booking = question -> answer(question, 0, 0);
    private RequestListener bookingService;
    private String branch;
    private volatile String room;

    @BeforeEach
    void aRoomAndABookingService() {
        // The default client repeats a 503 by itself, after Retry-After. This one needs a body in every POST.
        rest.getRestTemplate().setRequestFactory(new SimpleClientHttpRequestFactory());
        var responder = new RequestResponder(sender, codec).on(BookingCheck.CHECK, question -> {
            if (!question.path("roomId").asText().equals(room)) {
                return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "left by an earlier test");
            }
            asked.add(question);
            return booking.apply(question);
        });
        bookingService = new RequestListener(kafka.consumerFactory(), responder, "fake-booking");
        bookingService.start();
        branch = createBranch(alice, "hcmc");
        room = createRoom();
    }

    @AfterEach
    void stopBookingService() {
        bookingService.stop();
    }

    @Test
    void movesTheRoomToTheArchiveWithItsDataAndIdInOneTransaction() {
        shard("VN").update("""
                INSERT INTO room_image (image_id, room_id, object_key, public_url, thumb_url, sort_order, width_px,
                    height_px, size_bytes) VALUES (?, ?::uuid, 'k', 'https://img/f.webp', 'https://img/t.webp', 0, 9, 9, 9)""",
                UUID.randomUUID(), room);
        JsonNode before = get(alice, "/api/v1/rooms/" + room).getBody();
        assertThat(before.get("images")).hasSize(1);

        ResponseEntity<JsonNode> response = archive(Map.of("reason", " Closed for good "));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("room")).isEqualTo(before);
        assertThat(response.getBody().get("reason").asText()).isEqualTo("Closed for good");
        assertThat(get(alice, "/api/v1/rooms/archived/" + room).getBody()).isEqualTo(response.getBody());
        assertThat(get(alice, "/api/v1/branches/" + branch + "/rooms/archived").getBody())
                .extracting(r -> r.get("roomId").asText()).containsExactly(room);
        // It is no longer a live room.
        assertThat(get(alice, "/api/v1/rooms/" + room).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get(alice, "/api/v1/branches/" + branch + "/rooms").getBody()).isEmpty();
        for (String table : List.of("room", "room_image", "room_amenity", "room_archive_request")) {
            assertThat(count("VN", table)).as(table).isZero();
        }
        // xmin is the PostgreSQL transaction that inserted a row.
        assertThat(shard("VN").queryForObject("""
                SELECT a.xmin = o.xmin FROM room_archive a JOIN outbox_event o ON o.aggregate_id = a.room_id::text
                ORDER BY o.created_at DESC LIMIT 1""", Boolean.class)).isTrue();
        assertThat(shard("VN").queryForObject("SELECT archived_by FROM room_archive", UUID.class)).isEqualTo(alice);
        assertThat(asked).hasSize(1);
        assertThat(asked.getFirst().get("roomId").asText()).isEqualTo(room);
        assertThat(asked.getFirst().get("sourceVersion").asLong()).isEqualTo(1);
    }

    @Test
    void theLastEventSaysTheRoomIsArchived() throws Exception {
        archive(null);

        JsonNode last = lastEvent();
        assertThat(last.get("roomId").asText()).isEqualTo(room);
        assertThat(last.get("status").asText()).isEqualTo("ARCHIVED");
        assertThat(last.get("bookable").asBoolean()).isFalse();
        assertThat(last.get("sourceVersion").asLong()).isEqualTo(2);
        assertThat(last.get("name").asText()).isEqualTo("Deluxe Double");
    }

    @ParameterizedTest
    @CsvSource({"2, 1, ROOM_HAS_BOOKINGS, The room has 2 bookings that have not ended",
        "1, 0, ROOM_HAS_BOOKINGS, The room has 1 booking that has not ended",
        "0, 1, ROOM_BEING_BOOKED, A guest is booking this room right now"})
    void aRoomInUseIsRefusedAndOpenedAgain(int bookings, int holds, String code, String message) throws Exception {
        booking = question -> answer(question, bookings, holds);

        ResponseEntity<JsonNode> response = archive(null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(errorCode(response)).isEqualTo(code);
        assertThat(response.getBody().at("/error/message").asText()).startsWith(message);
        assertNotArchivedAndOpenAgain();
    }

    @Test
    void withoutAnAnswerTheRoomIsNotArchived() throws Exception {
        bookingService.stop();

        ResponseEntity<JsonNode> response = archive(null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(errorCode(response)).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(response.getBody().at("/error/message").asText()).contains("it was not archived");
        assertNotArchivedAndOpenAgain();
    }

    @Test
    void anAnswerAboutAnotherVersionIsNotAnAnswer() throws Exception {
        booking = question -> Reply.ok(Map.of("roomId", room, "sourceVersion", 9, "closed", true,
                "activeBookings", 0, "activeHolds", 0));

        assertThat(archive(null).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertNotArchivedAndOpenAgain();
    }

    @Test
    void asksAgainWhileBookingHasNotSeenTheLastChange() {
        booking = question -> asked.size() < 3
                ? Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "behind") : answer(question, 0, 0);

        assertThat(archive(null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(asked).hasSize(3);
    }

    @Test
    void anEditSavedDuringTheQuestionWinsAndASecondArchiveWaits() throws Exception {
        var question = new CountDownLatch(1);
        var edited = new CountDownLatch(1);
        booking = asking -> {
            question.countDown();
            await(edited);
            return answer(asking, 0, 0);
        };
        var archiving = CompletableFuture.supplyAsync(() -> archive(null));
        await(question);

        assertThat(errorCode(archive(null))).isEqualTo("ARCHIVE_IN_PROGRESS");
        Map<String, Object> edit = room();
        edit.putAll(Map.of("name", "Garden Twin", "bookable", true));
        assertThat(put(alice, "/api/v1/rooms/" + room, "1", edit).getStatusCode()).isEqualTo(HttpStatus.OK);
        edited.countDown();

        assertThat(errorCode(archiving.get(20, TimeUnit.SECONDS))).isEqualTo("VERSION_CONFLICT");
        JsonNode kept = get(alice, "/api/v1/rooms/" + room).getBody();
        assertThat(kept.get("name").asText()).isEqualTo("Garden Twin");
        assertThat(kept.get("version").asLong()).isEqualTo(2); // the edit's own event opens it in Booking
        assertThat(count("VN", "room_archive_request")).isZero();
    }

    @Test
    void theMoveWaitsForAnEditThatIsNotCommittedYet() throws Exception {
        var written = new CountDownLatch(1);
        doAnswer(call -> {
            Object saved = call.callRealMethod();
            written.countDown();
            awaitBlockedTransaction("VN"); // the archive, at the room this edit has changed
            return saved;
        }).when(outbox).roomUpserted(any(), any(), any());
        Map<String, Object> edit = room();
        edit.putAll(Map.of("name", "Garden Twin", "bookable", true));
        var editing = new CompletableFuture<ResponseEntity<JsonNode>>();
        booking = asking -> {
            editing.completeAsync(() -> put(alice, "/api/v1/rooms/" + room, "1", edit));
            await(written);
            return answer(asking, 0, 0);
        };

        assertThat(errorCode(archive(null))).isEqualTo("VERSION_CONFLICT");

        assertThat(editing.get(20, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(count("VN", "room_archive")).isZero();
        assertThat(get(alice, "/api/v1/rooms/" + room).getBody().get("name").asText()).isEqualTo("Garden Twin");
        assertThat(lastEvent().get("status").asText()).isEqualTo("ACTIVE");
        assertThat(lastEvent().get("sourceVersion").asLong()).isEqualTo(2);
    }

    @Test
    void nothingMovesWhenTheEventCantBeSaved() throws Exception {
        doThrow(new IllegalStateException("outbox is broken")).when(outbox).roomArchived(any(), any(), any(), any());

        assertThat(archive(null).getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertNotArchivedAndOpenAgain();
    }

    @Test
    void onlyTheOwnerArchivesAndARepeatGivesTheSameRoom() {
        assertThat(post(bob, "/api/v1/rooms/" + room + "/archive", Map.of()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(alice, "/api/v1/rooms/" + UUID.randomUUID() + "/archive", Map.of()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(archive(Map.of("reason", "x".repeat(301))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(asked).isEmpty();

        ResponseEntity<JsonNode> first = archive(null);
        ResponseEntity<JsonNode> second = archive(Map.of("reason", "Another reason"));

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(asked).hasSize(1);
    }

    @Test
    void aRequestLeftByACrashOpensTheRoomAgain() throws Exception {
        leaveRequest("now()");
        archiver.settleOldRequests();
        assertThat(count("VN", "room_archive_request")).as("a request that still runs").isEqualTo(1);

        leaveRequest("now() - interval '2 minutes'");
        archiver.settleOldRequests();
        assertNotArchivedAndOpenAgain();
    }

    @Test
    void aDirectoryOutageAfterTheMoveIsRepairedLater() {
        doThrow(new IllegalStateException("directory is down")).when(routes).markRoomArchived(any());

        ResponseEntity<JsonNode> moved = archive(null);
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(archive(null).getBody()).isEqualTo(moved.getBody());

        doCallRealMethod().when(routes).markRoomArchived(any());
        shard("VN").update("UPDATE room_archive_request SET requested_at = now() - interval '2 minutes'");
        archiver.settleOldRequests();

        assertThat(count("VN", "room_archive_request")).isZero();
        assertThat(get(alice, "/api/v1/rooms/archived/" + room).getBody()).isEqualTo(moved.getBody());
    }

    /** The room is as before, at its next version, and that version is published so Booking opens it. */
    private void assertNotArchivedAndOpenAgain() throws Exception {
        assertThat(count("VN", "room_archive")).isZero();
        assertThat(count("VN", "room_archive_request")).isZero();
        JsonNode kept = get(alice, "/api/v1/rooms/" + room).getBody();
        assertThat(kept.get("version").asLong()).isEqualTo(2);
        assertThat(kept.get("amenities")).hasSize(2);
        JsonNode last = lastEvent();
        assertThat(last.get("sourceVersion").asLong()).isEqualTo(2);
        assertThat(last.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(last.get("bookable").asBoolean()).isTrue();
    }

    private JsonNode lastEvent() throws Exception {
        return json.readTree(shard("VN").queryForObject("""
                SELECT payload FROM outbox_event WHERE aggregate_id = ? ORDER BY created_at DESC LIMIT 1""",
                String.class, room)).path("payload");
    }

    private void leaveRequest(String requestedAt) {
        shard("VN").update("DELETE FROM room_archive_request");
        shard("VN").update("INSERT INTO room_archive_request (room_id, version, requested_at) VALUES (?::uuid, 1, "
                + requestedAt + ")", room);
    }

    private ResponseEntity<JsonNode> archive(Map<String, Object> body) {
        return post(alice, "/api/v1/rooms/" + room + "/archive", body == null ? Map.of() : body);
    }

    private String createRoom() {
        return post(alice, "/api/v1/branches/" + branch + "/rooms", new HashMap<>(room())).getBody().get("roomId").asText();
    }

    private static Reply<?> answer(JsonNode question, int bookings, int holds) {
        return Reply.ok(Map.of("roomId", question.get("roomId"), "sourceVersion", question.get("sourceVersion"),
                "closed", bookings + holds == 0, "activeBookings", bookings, "activeHolds", holds));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
