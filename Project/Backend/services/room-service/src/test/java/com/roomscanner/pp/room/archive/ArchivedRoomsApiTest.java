package com.roomscanner.pp.room.archive;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.room.RoomServiceTestSupport;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Reading archived rooms. These tests write the archive rows themselves, as {@link RoomArchiver} does: the room_route is
 * marked archived and the row is in room_archive on the branch's shard. {@link RoomArchiveApiTest} archives for real.
 */
class ArchivedRoomsApiTest extends RoomServiceTestSupport {

    @Test
    void listsAPropertysArchivedRoomsNewestFirst() {
        String branch = createBranch(alice, "hcmc");
        archive("VN", branch, UUID.randomUUID(), "Attic Twin", Instant.parse("2026-11-02T03:00:00Z"));
        archive("VN", branch, UUID.randomUUID(), "Family Bunk", Instant.parse("2026-12-01T03:00:00Z"));

        ResponseEntity<JsonNode> response = get(alice, "/api/v1/branches/" + branch + "/rooms/archived");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).extracting(r -> r.get("name").asText()).containsExactly("Family Bunk", "Attic Twin");
        JsonNode first = response.getBody().get(0);
        assertThat(first.get("roomType").asText()).isEqualTo("SINGLE_TWIN_BED");
        assertThat(first.at("/pricePerNight/amount").asLong()).isEqualTo(850_000);
        assertThat(first.at("/pricePerNight/currency").asText()).isEqualTo("VND");
        assertThat(first.get("archivedAt").asText()).isEqualTo("2026-12-01T03:00:00Z");
    }

    @Test
    void showsOneArchivedRoomAsItWasWhenArchived() {
        String branch = createBranch(alice, "new-york");
        UUID room = UUID.randomUUID();
        archive("US", branch, room, "Attic Twin", Instant.parse("2026-11-02T03:00:00Z"));

        ResponseEntity<JsonNode> response = get(alice, "/api/v1/rooms/archived/" + room);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().at("/room/roomId").asText()).isEqualTo(room.toString());
        assertThat(response.getBody().at("/room/description").asText()).isEqualTo("Under the roof");
        assertThat(response.getBody().at("/room/amenities/0").asText()).isEqualTo("FREE_WIFI");
        assertThat(response.getBody().at("/room/images/0/thumbUrl").asText()).isEqualTo("https://img/t.jpg");
        assertThat(response.getBody().get("reason").asText()).isEqualTo("Closed for good");
        assertThat(response.getBody().get("archivedAt").asText()).isEqualTo("2026-11-02T03:00:00Z");
    }

    @Test
    void anArchivedRoomIsNotALiveRoomAndALiveRoomIsNotArchived() {
        String branch = createBranch(alice, "hcmc");
        UUID archived = UUID.randomUUID();
        archive("VN", branch, archived, "Attic Twin", Instant.now());
        String live = post(alice, "/api/v1/branches/" + branch + "/rooms", room()).getBody().get("roomId").asText();

        assertThat(get(alice, "/api/v1/rooms/" + archived).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get(alice, "/api/v1/rooms/archived/" + live).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get(alice, "/api/v1/branches/" + branch + "/rooms").getBody())
                .extracting(r -> r.get("roomId").asText()).containsExactly(live);
    }

    @Test
    void anotherProviderCannotSeeThem() {
        String branch = createBranch(alice, "hcmc");
        UUID room = UUID.randomUUID();
        archive("VN", branch, room, "Attic Twin", Instant.now());

        assertThat(get(bob, "/api/v1/rooms/archived/" + room).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(bob, "/api/v1/branches/" + branch + "/rooms/archived").getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get(alice, "/api/v1/rooms/archived/" + UUID.randomUUID()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private void archive(String country, String branchId, UUID roomId, String name, Instant archivedAt) {
        directory().update("INSERT INTO room_route (room_id, branch_id, country_code, archived) VALUES (?, ?::uuid, ?, true)",
                roomId, branchId, country);
        String currency = country.equals("US") ? "USD" : "VND";
        String snapshot = """
                {"roomId":"%s","branchId":"%s","name":"%s","description":"Under the roof","roomType":"SINGLE_TWIN_BED",
                 "maxGuests":2,"quantity":3,"pricePerNight":{"amount":850000,"currency":"%s"},
                 "availableFrom":"2026-01-01","availableUntil":null,"bookable":true,"amenities":["FREE_WIFI"],
                 "images":[{"url":"https://img/f.jpg","thumbUrl":"https://img/t.jpg","sortOrder":0,"altText":null}],
                 "version":4,"createdAt":"2025-06-01T00:00:00Z","updatedAt":"2026-10-01T00:00:00Z"}
                """.formatted(roomId, branchId, name, currency);
        shard(country).update("""
                INSERT INTO room_archive (room_id, branch_id, provider_id, name, room_type, price_per_night_minor, currency,
                    images, amenities, snapshot, archived_at, archived_by, reason)
                VALUES (?, ?::uuid, ?, ?, 'SINGLE_TWIN_BED', 850000, ?, '[]'::jsonb, '["FREE_WIFI"]'::jsonb, ?::jsonb, ?, ?,
                    'Closed for good')""",
                roomId, branchId, alice, name, currency, snapshot, Timestamp.from(archivedAt), alice);
    }
}
