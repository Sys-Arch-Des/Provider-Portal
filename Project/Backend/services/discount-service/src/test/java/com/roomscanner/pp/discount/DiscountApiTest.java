package com.roomscanner.pp.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.roomscanner.pp.discount.repository.RoomPolicyRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** REST API of M2-15 against a real PostgreSQL: CRUD, draft/start/end, ownership 403, one package per room. */
@SpringBootTest(properties = "eureka.client.enabled=false")
@AutoConfigureMockMvc
@Testcontainers
class DiscountApiTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final String BASE = "/api/v1/discounts";
    private static final String HEADER = "X-Provider-Id";

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RoomPolicyRepository policies;

    private final UUID providerA = UUID.randomUUID();
    private final UUID providerB = UUID.randomUUID();
    private final UUID room101 = UUID.randomUUID();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM room_policy");
        jdbc.update("DELETE FROM discount_package");
    }

    // ---- Packages ----

    @Test
    void createListAndGetAPackage() throws Exception {
        String id = createPackage(providerA, "Summer stay", "10", false);

        mvc.perform(as(providerA, get(BASE + "/packages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("Summer stay"))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"));

        mvc.perform(as(providerA, get(BASE + "/packages/" + id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.discountPercent").value(10.0));
    }

    @Test
    void listShowsOnlyMyPackages() throws Exception {
        createPackage(providerA, "Mine", "10", false);
        createPackage(providerB, "Theirs", "20", false);

        mvc.perform(as(providerA, get(BASE + "/packages")))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("Mine"));
    }

    @Test
    void draftCanBeEditedThenStarted() throws Exception {
        String id = createPackage(providerA, "Draft", "5", true);

        mvc.perform(as(providerA, put(BASE + "/packages/" + id)).content(body("Early bird", "12.5", false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Early bird"))
                .andExpect(jsonPath("$.status").value("DRAFT"));

        mvc.perform(as(providerA, post(BASE + "/packages/" + id + "/start")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        // Once started, the name and percentage are fixed.
        mvc.perform(as(providerA, put(BASE + "/packages/" + id)).content(body("Changed", "50", false)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PACKAGE_NOT_DRAFT"));
    }

    @Test
    void endingKeepsThePackageAndFreesItsRooms() throws Exception {
        String id = createPackage(providerA, "Summer stay", "10", false);
        assign(providerA, room101, id).andExpect(status().isOk());

        mvc.perform(as(providerA, post(BASE + "/packages/" + id + "/end")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelledAt").isNotEmpty());

        assertThat(policies.findById(room101)).isEmpty();
        mvc.perform(as(providerA, get(BASE + "/packages/" + id))).andExpect(status().isOk());

        mvc.perform(as(providerA, post(BASE + "/packages/" + id + "/end")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PACKAGE_NOT_ACTIVE"));
    }

    @Test
    void invalidPercentOrNameIsRejected() throws Exception {
        for (String percent : new String[] {"0", "100.01", "-5", "10.123"}) {
            mvc.perform(as(providerA, post(BASE + "/packages")).content(body("Bad", percent, false)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }
        mvc.perform(as(providerA, post(BASE + "/packages")).content(body("  ", "10", false)))
                .andExpect(status().isBadRequest());
    }

    // ---- Ownership ----

    @Test
    void anotherProvidersPackageIsForbidden() throws Exception {
        String id = createPackage(providerA, "Mine", "10", true);

        mvc.perform(as(providerB, get(BASE + "/packages/" + id))).andExpect(status().isForbidden());
        mvc.perform(as(providerB, put(BASE + "/packages/" + id)).content(body("Hack", "90", false)))
                .andExpect(status().isForbidden());
        mvc.perform(as(providerB, post(BASE + "/packages/" + id + "/start"))).andExpect(status().isForbidden());
        mvc.perform(as(providerB, post(BASE + "/packages/" + id + "/end"))).andExpect(status().isForbidden());
    }

    @Test
    void cannotUseAnotherProvidersPackageOrRoom() throws Exception {
        String packageOfA = createPackage(providerA, "A", "10", false);
        String packageOfB = createPackage(providerB, "B", "20", false);

        assign(providerB, room101, packageOfA).andExpect(status().isForbidden());

        assign(providerA, room101, packageOfA).andExpect(status().isOk());
        assign(providerB, room101, packageOfB).andExpect(status().isForbidden());
        mvc.perform(as(providerB, delete(BASE + "/rooms/" + room101 + "/package"))).andExpect(status().isForbidden());
    }

    @Test
    void missingProviderHeaderIsUnauthorized() throws Exception {
        mvc.perform(get(BASE + "/packages"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void unknownPackageIsNotFound() throws Exception {
        mvc.perform(as(providerA, get(BASE + "/packages/" + UUID.randomUUID()))).andExpect(status().isNotFound());
    }

    // ---- Room policies ----

    @Test
    void aRoomHasOnlyOnePackage() throws Exception {
        String first = createPackage(providerA, "First", "10", false);
        String second = createPackage(providerA, "Second", "15", false);

        assign(providerA, room101, first).andExpect(status().isOk());
        assign(providerA, room101, second)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packageId").value(second));

        mvc.perform(as(providerA, get(BASE + "/rooms")))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].packageId").value(second));
    }

    @Test
    void draftCannotBeGivenToARoom() throws Exception {
        String draft = createPackage(providerA, "Draft", "10", true);

        assign(providerA, room101, draft)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PACKAGE_NOT_ACTIVE"));
    }

    @Test
    void unassignRemovesThePackage() throws Exception {
        String id = createPackage(providerA, "Summer stay", "10", false);
        assign(providerA, room101, id).andExpect(status().isOk());

        mvc.perform(as(providerA, delete(BASE + "/rooms/" + room101 + "/package"))).andExpect(status().isNoContent());
        assertThat(policies.findById(room101)).isEmpty();

        mvc.perform(as(providerA, delete(BASE + "/rooms/" + room101 + "/package"))).andExpect(status().isNotFound());
    }

    // ---- Helpers ----

    private String createPackage(UUID provider, String name, String percent, boolean draft) throws Exception {
        String response = mvc.perform(as(provider, post(BASE + "/packages")).content(body(name, percent, draft)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(response);
        return node.get("packageId").asText();
    }

    private org.springframework.test.web.servlet.ResultActions assign(UUID provider, UUID room, String packageId)
            throws Exception {
        return mvc.perform(as(provider, put(BASE + "/rooms/" + room + "/package"))
                .content("{\"packageId\":\"" + packageId + "\"}"));
    }

    private static MockHttpServletRequestBuilder as(UUID provider, MockHttpServletRequestBuilder request) {
        return request.header(HEADER, provider.toString()).contentType(MediaType.APPLICATION_JSON);
    }

    private static String body(String name, String percent, boolean draft) {
        return "{\"name\":\"" + name + "\",\"discountPercent\":" + percent + ",\"draft\":" + draft + "}";
    }
}
