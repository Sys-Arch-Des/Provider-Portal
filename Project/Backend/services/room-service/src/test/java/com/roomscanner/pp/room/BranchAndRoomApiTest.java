package com.roomscanner.pp.room;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class BranchAndRoomApiTest extends RoomServiceTestSupport {

    @Test
    void createsAndShowsABranchOnTheShardOfItsCitysCountry() {
        ResponseEntity<JsonNode> created = post(alice, "/api/v1/branches", branchIn("new-york"));

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().get("countryCode").asText()).isEqualTo("US");
        assertThat(created.getBody().get("version").asLong()).isEqualTo(1);
        assertThat(count("US", "branch")).isEqualTo(1);
        assertThat(count("VN", "branch")).isZero();

        ResponseEntity<JsonNode> shown = get(alice, "/api/v1/branches/" + created.getBody().get("branchId").asText());
        assertThat(shown.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(shown.getBody()).isEqualTo(created.getBody());
    }

    @Test
    void createsAndShowsARoomOnItsBranchsShardWithTheCitysCurrency() {
        String branch = createBranch(alice, "hcmc");

        ResponseEntity<JsonNode> created = post(alice, "/api/v1/branches/" + branch + "/rooms", room());

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = created.getBody();
        assertThat(body.at("/pricePerNight/amount").asLong()).isEqualTo(1_200_000);
        assertThat(body.at("/pricePerNight/currency").asText()).isEqualTo("VND");
        assertThat(body.get("bookable").asBoolean()).isTrue();
        assertThat(body.get("amenities")).extracting(JsonNode::asText).containsExactly("FREE_WIFI", "KITCHEN");
        assertThat(count("VN", "room")).isEqualTo(1);
        assertThat(count("US", "room")).isZero();

        assertThat(get(alice, "/api/v1/rooms/" + body.get("roomId").asText()).getBody()).isEqualTo(body);
        assertThat(get(alice, "/api/v1/branches/" + branch + "/rooms").getBody()).containsExactly(body);
    }

    @Test
    void listsOnlyTheCallersBranchesFromBothCountriesNewestFirst() {
        String vietnam = createBranch(alice, "hanoi");
        String usa = createBranch(alice, "chicago");
        createBranch(bob, "hanoi");

        assertThat(get(alice, "/api/v1/branches").getBody())
                .extracting(branch -> branch.get("branchId").asText()).containsExactly(usa, vietnam);
        assertThat(get(UUID.randomUUID(), "/api/v1/branches").getBody()).isEmpty();
    }

    @Test
    void aBranchIdIsReadFromItsOwnShardOnly() {
        String branch = createBranch(alice, "hcmc");
        // Point the directory at the other shard: if the service looked on every shard it would still find the branch.
        directory().update("UPDATE branch_route SET country_code = 'US'");

        assertThat(get(alice, "/api/v1/branches/" + branch).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void createsABranchFromTheAddAPropertyFormWithoutPostcodeOrPhone() {
        Map<String, Object> body = Map.of("name", "Lotus Riverside, Old Town", "addressLine", "Tran Phu Street",
                "district", " Minh An ", "cityCode", "da-nang");

        ResponseEntity<JsonNode> created = post(alice, "/api/v1/branches", body);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().get("district").asText()).isEqualTo("Minh An");
        assertThat(created.getBody().get("countryCode").asText()).isEqualTo("VN");
        assertThat(created.getBody().get("postcode").isNull()).isTrue();
        assertThat(created.getBody().get("phone").isNull()).isTrue();
    }

    @Test
    void rejectsAPhoneThatIsNotOne() {
        Map<String, Object> body = branchIn("hcmc");
        body.put("phone", "call me");

        assertThat(post(alice, "/api/v1/branches", body).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void listsTheCitiesOfTheSubregionByCountryAndName() {
        ResponseEntity<JsonNode> response = get(null, "/api/v1/cities");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).extracting(city -> city.get("cityCode").asText())
                .containsExactly("chicago", "los-angeles", "new-york", "da-nang", "hanoi", "hcmc", "viet-tri");
        assertThat(response.getBody().get(3).get("currency").asText()).isEqualTo("VND");
        JsonNode vietTri = response.getBody().get(6);
        assertThat(vietTri.get("name").asText()).isEqualTo("Viet Tri, Phu Tho");
        assertThat(vietTri.get("countryCode").asText()).isEqualTo("VN");
        assertThat(vietTri.get("currency").asText()).isEqualTo("VND");
    }

    @Test
    void createsABranchAndARoomInVietTriOnTheVietnamShard() {
        ResponseEntity<JsonNode> branch = post(alice, "/api/v1/branches", branchIn("viet-tri"));

        assertThat(branch.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(branch.getBody().get("cityCode").asText()).isEqualTo("viet-tri");
        assertThat(branch.getBody().get("countryCode").asText()).isEqualTo("VN");

        ResponseEntity<JsonNode> room = post(alice,
                "/api/v1/branches/" + branch.getBody().get("branchId").asText() + "/rooms", room());

        assertThat(room.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(room.getBody().at("/pricePerNight/currency").asText()).isEqualTo("VND");
        assertThat(count("VN", "branch")).isEqualTo(1);
        assertThat(count("VN", "room")).isEqualTo(1);
        assertThat(count("US", "branch")).isZero();
    }

    @Test
    void rejectsACityOutsideTheSubregionAndSavesNothing() {
        ResponseEntity<JsonNode> response = post(alice, "/api/v1/branches", branchIn("paris"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(errorCode(response)).isEqualTo("CITY_OUTSIDE_SUBREGION");
        assertThat(directory().queryForObject("SELECT count(*) FROM branch_route", Integer.class)).isZero();
    }

    @Test
    void anotherProviderGets403AndChangesNothing() {
        String branch = createBranch(alice, "hcmc");
        String room = post(alice, "/api/v1/branches/" + branch + "/rooms", room()).getBody().get("roomId").asText();

        ResponseEntity<JsonNode> write = post(bob, "/api/v1/branches/" + branch + "/rooms", room());

        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(errorCode(write)).isEqualTo("FORBIDDEN");
        assertThat(count("VN", "room")).isEqualTo(1);
        for (String path : List.of("/branches/" + branch, "/branches/" + branch + "/rooms", "/rooms/" + room)) {
            assertThat(get(bob, "/api/v1" + path).getStatusCode()).as(path).isEqualTo(HttpStatus.FORBIDDEN);
        }
    }

    @Test
    void aRequestWithoutAProviderGets401() {
        ResponseEntity<JsonNode> response = post(null, "/api/v1/branches", branchIn("hcmc"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(errorCode(response)).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void aProviderIdThatIsNotAUuidGets400() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Provider-Id", "alice");

        ResponseEntity<JsonNode> response =
                rest.exchange("/api/v1/branches", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(errorCode(response)).isEqualTo("VALIDATION_ERROR");
        assertThat(response.getBody().at("/error/message").asText()).contains("X-Provider-Id");
    }

    @Test
    void unknownIdsGet404() {
        String unknown = UUID.randomUUID().toString();

        for (String path : List.of("/branches/" + unknown, "/branches/" + unknown + "/rooms", "/rooms/" + unknown)) {
            ResponseEntity<JsonNode> response = get(alice, "/api/v1" + path);
            assertThat(response.getStatusCode()).as(path).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(errorCode(response)).isEqualTo("NOT_FOUND");
        }
    }

    @ParameterizedTest
    @CsvSource({
            "name, '', name",
            "quantity, 0, quantity",
            "maxGuests, 0, maxGuests",
            "pricePerNightMinor, 0, pricePerNightMinor",
            "pricePerNightMinor, 10000000001, pricePerNightMinor", // one above the limit
            "roomType, PENTHOUSE, roomType",
            "availableUntil, 2027-01-01, availableUntil",
    })
    void invalidRoomFieldsGet400NamingTheField(String field, String value, String named) {
        String branch = createBranch(alice, "hcmc");
        Map<String, Object> body = room();
        body.put("availableFrom", "2027-02-01");
        body.put(field, value);

        ResponseEntity<JsonNode> response = post(alice, "/api/v1/branches/" + branch + "/rooms", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(errorCode(response)).isEqualTo("VALIDATION_ERROR");
        assertThat(response.getBody().at("/error/message").asText()).contains(named);
        assertThat(count("VN", "room")).isZero();
    }

    @Test
    void theHighestPriceIsAccepted() {
        Map<String, Object> body = room();
        body.put("pricePerNightMinor", 10_000_000_000L);

        ResponseEntity<JsonNode> response =
                post(alice, "/api/v1/branches/" + createBranch(alice, "hcmc") + "/rooms", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().at("/pricePerNight/amount").asLong()).isEqualTo(10_000_000_000L);
    }

    @Test
    void anAmenityOutsideTheFixedListGets400() {
        String branch = createBranch(alice, "hcmc");
        Map<String, Object> body = room();
        body.put("amenities", List.of("FREE_WIFI", "HELIPAD"));

        ResponseEntity<JsonNode> response = post(alice, "/api/v1/branches/" + branch + "/rooms", body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().at("/error/message").asText()).contains("HELIPAD").doesNotContain("FREE_WIFI");
        assertThat(count("VN", "room")).isZero();
    }
}
