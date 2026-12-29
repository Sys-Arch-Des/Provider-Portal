package com.roomscanner.pp.room.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.room.RoomServiceTestSupport;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** PUT /api/v1/rooms/{roomId} (M2-65). */
class RoomUpdateApiTest extends RoomServiceTestSupport {

    private JsonNode created;
    private String path;

    @BeforeEach
    void createARoom() {
        created = post(alice, "/api/v1/branches/" + createBranch(alice, "hcmc") + "/rooms", room()).getBody();
        path = "/api/v1/rooms/" + created.get("roomId").asText();
    }

    @Test
    void theSavedRoomShowsEveryNewValueAfterAReload() {
        ResponseEntity<JsonNode> saved = put(alice, path, "1", edited());

        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode room = get(alice, path).getBody();
        assertThat(room).isEqualTo(saved.getBody());
        assertThat(room.get("name").asText()).isEqualTo("Garden Twin");
        assertThat(room.get("description").asText()).isEqualTo("Faces the garden");
        assertThat(room.get("roomType").asText()).isEqualTo("SINGLE_TWIN_BED");
        assertThat(room.get("maxGuests").asInt()).isEqualTo(3);
        assertThat(room.get("quantity").asInt()).isEqualTo(2);
        assertThat(room.at("/pricePerNight/amount").asLong()).isEqualTo(990_000);
        assertThat(room.get("availableFrom").asText()).isEqualTo("2027-02-01");
        assertThat(room.get("availableUntil").asText()).isEqualTo("2027-06-30");
        assertThat(room.get("bookable").asBoolean()).isFalse();
        assertThat(room.get("version").asLong()).isEqualTo(2);
        // Kitchen went, pets came, Wi-Fi stayed.
        assertThat(room.get("amenities")).extracting(JsonNode::asText).containsExactly("FREE_WIFI", "PETS_ALLOWED");

        for (String fixed : List.of("roomId", "branchId", "createdAt")) {
            assertThat(room.get(fixed)).as(fixed).isEqualTo(created.get(fixed));
        }
        assertThat(room.at("/pricePerNight/currency").asText()).isEqualTo("VND");
    }

    @Test
    void leavingOutADateOrTheDescriptionClearsIt() {
        put(alice, path, "1", edited());
        Map<String, Object> body = edited();
        List.of("availableFrom", "availableUntil", "description").forEach(body::remove);

        JsonNode room = put(alice, path, "2", body).getBody();

        assertThat(room.get("availableFrom").isNull()).isTrue();
        assertThat(room.get("availableUntil").isNull()).isTrue();
        assertThat(room.get("description").asText()).isEmpty();
    }

    @Test
    void aChangeOfOnlyTheAmenitiesIsANewVersion() {
        Map<String, Object> body = room();
        body.put("bookable", true);
        body.put("amenities", List.of());

        JsonNode room = put(alice, path, "1", body).getBody();

        assertThat(room.get("amenities")).isEmpty();
        assertThat(room.get("version").asLong()).isEqualTo(2);
    }

    @Test
    void aRetiredAmenityMayStayButNotBeAdded() {
        shard("VN").update("UPDATE amenity SET active = false WHERE code IN ('KITCHEN', 'WASHING_MACHINE')");
        try {
            Map<String, Object> body = edited();
            body.put("amenities", List.of("KITCHEN"));
            assertThat(put(alice, path, "1", body).getStatusCode()).isEqualTo(HttpStatus.OK);

            body.put("amenities", List.of("KITCHEN", "WASHING_MACHINE"));
            assertField(put(alice, path, "2", body), "amenities");
        } finally {
            shard("VN").update("UPDATE amenity SET active = true");
        }
    }

    @Test
    void anotherProvidersRoomAnswers403AndStaysAsItWas() {
        ResponseEntity<JsonNode> refused = put(bob, path, "1", edited());

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(errorCode(refused)).isEqualTo("FORBIDDEN");
        assertUnchanged();
    }

    @Test
    void anUnknownRoomAnswers404() {
        assertThat(put(alice, "/api/v1/rooms/" + UUID.randomUUID(), "1", edited()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @ParameterizedTest
    @CsvSource({
            "name, ''",
            "maxGuests, 0",
            "quantity, 0",
            "quantity, 99999999999",
            "pricePerNightMinor, 0",
            "pricePerNightMinor, 10000000001",
            "roomType, PENTHOUSE",
            "availableFrom, tomorrow",
            "availableUntil, 2027-01-01",
            "bookable,",
            "amenities,",
    })
    void aWrongValueIsNamedByItsFieldAndSavesNothing(String field, String value) {
        Map<String, Object> body = edited();
        body.put(field, value);

        assertField(put(alice, path, "1", body), field);
        assertUnchanged();
    }

    @Test
    void anUnknownAmenityIsNamedByItsField() {
        Map<String, Object> body = edited();
        body.put("amenities", List.of("FREE_WIFI", "HELIPAD"));

        assertField(put(alice, path, "1", body), "amenities");
        assertUnchanged();
    }

    @Test
    void aSecondEditOfTheSameVersionIsRefusedAndKeepsTheFirst() {
        JsonNode first = put(alice, path, "1", edited()).getBody();
        Map<String, Object> other = edited();
        other.put("name", "Someone else's name");

        ResponseEntity<JsonNode> second = put(alice, path, "1", other);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(errorCode(second)).isEqualTo("VERSION_CONFLICT");
        assertThat(get(alice, path).getBody()).isEqualTo(first);
        assertThat(roomEvents()).isEqualTo(2); // created, and the first edit
    }

    @Test
    void editsAtTheSameMomentSaveExactlyOne() throws Exception {
        int editors = 6;
        CyclicBarrier start = new CyclicBarrier(editors);
        List<Future<ResponseEntity<JsonNode>>> edits = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(editors)) {
            for (int i = 0; i < editors; i++) {
                Map<String, Object> body = edited();
                body.put("name", "Editor " + i);
                edits.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return put(alice, path, "1", body);
                }));
            }
        }

        List<JsonNode> saved = new ArrayList<>();
        for (Future<ResponseEntity<JsonNode>> edit : edits) {
            ResponseEntity<JsonNode> response = edit.get();
            if (response.getStatusCode() == HttpStatus.OK) {
                saved.add(response.getBody());
            } else {
                assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(errorCode(response)).isEqualTo("VERSION_CONFLICT");
            }
        }
        assertThat(saved).hasSize(1);
        assertThat(get(alice, path).getBody()).isEqualTo(saved.getFirst());
        assertThat(roomEvents()).isEqualTo(2);
    }

    @Test
    void anEditWithoutAVersionIsRefused() {
        ResponseEntity<JsonNode> refused = put(alice, path, null, edited());

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_REQUIRED);
        assertThat(errorCode(refused)).isEqualTo("VERSION_REQUIRED");
        assertUnchanged();
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "0", "latest"})
    void aVersionThatIsNotANumberIsRefused(String ifMatch) {
        assertField(put(alice, path, ifMatch, edited()), "If-Match");
        assertUnchanged();
    }

    @Test
    void theVersionMayBeSentAsAnETag() {
        assertThat(put(alice, path, "\"1\"", edited()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private static Map<String, Object> edited() {
        return new HashMap<>(Map.of("name", " Garden Twin ", "description", "Faces the garden",
                "roomType", "SINGLE_TWIN_BED", "maxGuests", 3, "quantity", 2, "pricePerNightMinor", 990_000,
                "availableFrom", "2027-02-01", "availableUntil", "2027-06-30", "bookable", false,
                "amenities", List.of("FREE_WIFI", "PETS_ALLOWED")));
    }

    private static void assertField(ResponseEntity<JsonNode> response, String field) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(errorCode(response)).isEqualTo("VALIDATION_ERROR");
        assertThat(response.getBody().at("/error/fieldErrors")).extracting(e -> e.get("field").asText())
                .containsExactly(field);
        assertThat(response.getBody().at("/error/fieldErrors/0/message").asText()).isNotBlank();
    }

    private void assertUnchanged() {
        assertThat(get(alice, path).getBody()).isEqualTo(created);
        assertThat(roomEvents()).isEqualTo(1);
    }

    private int roomEvents() {
        return count("VN", "outbox_event WHERE event_type = 'room.upserted'");
    }
}
