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
import com.roomscanner.pp.discount.room.RoomOwners;
import com.roomscanner.pp.discount.service.DiscountService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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

/**
 * REST API of M2-15 against a real PostgreSQL: CRUD, draft/start/end, ownership 403, one package per room,
 * edge values, the contract error shape, and requests that arrive at the same time.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "discount.responder.enabled=false",
        "discount.room-events.enabled=false"})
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

    @Autowired
    RoomOwners owners;

    @Autowired
    DiscountService service;

    private final UUID providerA = UUID.randomUUID();
    private final UUID providerB = UUID.randomUUID();
    private final UUID room101 = UUID.randomUUID();
    private final UUID room102 = UUID.randomUUID();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM room_policy");
        jdbc.update("DELETE FROM discount_package");
        jdbc.update("DELETE FROM room_owner");
        // Both rooms are provider A's, as the Room Service's room.upserted events would say (#106).
        ownRoom(providerA, room101);
        ownRoom(providerA, room102);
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
        for (String percent : new String[] {"0", "90.01", "100", "-5", "10.123"}) {
            mvc.perform(as(providerA, post(BASE + "/packages")).content(body("Bad", percent, false)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }
        mvc.perform(as(providerA, post(BASE + "/packages")).content(body("  ", "10", false)))
                .andExpect(status().isBadRequest());

        // Editing a draft has the same limit (D23).
        String draft = createPackage(providerA, "Draft", "10", true);
        mvc.perform(as(providerA, put(BASE + "/packages/" + draft)).content(body("Draft", "90.01", false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void edgeValuesAreAccepted() throws Exception {
        String hundredChars = "x".repeat(100);
        for (String percent : new String[] {"0.01", "90"}) {
            mvc.perform(as(providerA, post(BASE + "/packages")).content(body("Edge " + percent, percent, false)))
                    .andExpect(status().isCreated());
        }
        mvc.perform(as(providerA, post(BASE + "/packages")).content(body(hundredChars, "10", false)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(hundredChars));
        mvc.perform(as(providerA, post(BASE + "/packages")).content(body(hundredChars + "y", "10", false)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void endingOnlyFreesThatPackagesRooms() throws Exception {
        String first = createPackage(providerA, "First", "10", false);
        String second = createPackage(providerA, "Second", "15", false);
        assign(providerA, room101, first).andExpect(status().isOk());
        assign(providerA, room102, second).andExpect(status().isOk());

        mvc.perform(as(providerA, post(BASE + "/packages/" + first + "/end"))).andExpect(status().isOk());

        assertThat(policies.findById(room101)).isEmpty();
        assertThat(policies.findById(room102)).get()
                .extracting(p -> p.getPackageId().toString()).isEqualTo(second);
    }

    @Test
    void unknownPathUsesTheContractErrorShape() throws Exception {
        mvc.perform(as(providerA, get(BASE + "/nothing-here")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.error.retryable").value(false));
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
    void anotherProvidersRoomIsForbiddenEvenBeforeItHasAPackage() throws Exception {
        // #106: room101 is A's and has no package yet. B must not be able to claim it with B's own package.
        String packageOfB = createPackage(providerB, "B", "20", false);

        assign(providerB, room101, packageOfB).andExpect(status().isForbidden());
        assertThat(policies.findById(room101)).isEmpty();
        mvc.perform(as(providerB, delete(BASE + "/rooms/" + room101 + "/package"))).andExpect(status().isForbidden());

        String packageOfA = createPackage(providerA, "A", "10", false);
        assign(providerA, room101, packageOfA).andExpect(status().isOk());
    }

    @Test
    void aRoomWithoutARoomEventYetIsNotFound() throws Exception {
        String id = createPackage(providerA, "A", "10", false);
        UUID unknownRoom = UUID.randomUUID();

        assign(providerA, unknownRoom, id)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        assertThat(policies.findById(unknownRoom)).isEmpty();
    }

    /** #201: an archived room loses its package, can't get a new one, and gets one again once it is restored. */
    @Test
    void anArchivedRoomHasNoPackageUntilItIsRestored() throws Exception {
        String id = createPackage(providerA, "A", "10", false);
        assign(providerA, room101, id).andExpect(status().isOk());

        archive(room101, 2, true);

        assertThat(policies.findById(room101)).isEmpty();
        assign(providerA, room101, id)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ROOM_ARCHIVED"));
        assertThat(policies.findById(room101)).isEmpty();
        assertThat(service.quoteDiscount(providerA, room101).discountPackageId()).isNull();

        archive(room101, 3, false); // restored
        assign(providerA, room101, id).andExpect(status().isOk());
        assertThat(service.quoteDiscount(providerA, room101).discountPackageId()).isNotNull();
    }

    @Test
    void anotherProvidersArchivedRoomIsStillForbidden() throws Exception {
        String packageOfB = createPackage(providerB, "B", "20", false);
        archive(room101, 2, true);

        assign(providerB, room101, packageOfB).andExpect(status().isForbidden());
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

        mvc.perform(as(providerA, delete(BASE + "/rooms/" + room101 + "/package")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.error.retryable").value(false));
    }

    // ---- Concurrency ----

    @Test
    void twoProvidersAssigningANewRoomAtOnceOnlyTheOwnerWinsAndNo500() throws Exception {
        String packageOfA = createPackage(providerA, "A", "10", false);
        String packageOfB = createPackage(providerB, "B", "20", false);

        List<Integer> statuses = runTogether(
                () -> assign(providerA, room101, packageOfA).andReturn().getResponse().getStatus(),
                () -> assign(providerB, room101, packageOfB).andReturn().getResponse().getStatus());

        // The room is A's (room events), so the winner no longer depends on who came first.
        assertThat(statuses).containsExactly(200, 403);
        assertThat(policies.findById(room101).orElseThrow().getProviderId()).isEqualTo(providerA);
        assertThat(policies.findById(room101).orElseThrow().getPackageId().toString()).isEqualTo(packageOfA);
    }

    @Test
    void aDoubleClickOnAssignSucceedsTwice() throws Exception {
        String id = createPackage(providerA, "A", "10", false);

        List<Integer> statuses = runTogether(
                () -> assign(providerA, room101, id).andReturn().getResponse().getStatus(),
                () -> assign(providerA, room101, id).andReturn().getResponse().getStatus());

        assertThat(statuses).containsExactly(200, 200);
        assertThat(policies.findByProviderId(providerA)).hasSize(1);
    }

    @Test
    void aDoubleClickOnUnassignGivesNoContentThenNotFound() throws Exception {
        for (int round = 0; round < 5; round++) {
            clean();
            String id = createPackage(providerA, "A " + round, "10", false);
            assign(providerA, room101, id).andExpect(status().isOk());

            List<Integer> statuses = runTogether(() -> unassign(providerA, room101), () -> unassign(providerA, room101));

            assertThat(statuses).containsExactlyInAnyOrder(204, 404);
            assertThat(policies.findById(room101)).isEmpty();
        }
    }

    @Test
    void editingAndStartingAtOnceNeverLosesTheEdit() throws Exception {
        for (int round = 0; round < 5; round++) {
            clean();
            String id = createPackage(providerA, "Draft " + round, "5", true);

            List<Integer> statuses = runTogether(
                    () -> mvc.perform(as(providerA, put(BASE + "/packages/" + id)).content(body("Edited", "12.5", false)))
                            .andReturn().getResponse().getStatus(),
                    () -> mvc.perform(as(providerA, post(BASE + "/packages/" + id + "/start")))
                            .andReturn().getResponse().getStatus());

            // Start always wins. The edit either ran first (200, and the started package keeps it) or after (409).
            assertThat(statuses.get(1)).isEqualTo(200);
            Map<String, Object> saved = jdbc.queryForMap(
                    "SELECT name, status FROM discount_package WHERE package_id = ?", UUID.fromString(id));
            assertThat(saved.get("status")).isEqualTo("ACTIVE");
            if (statuses.get(0) == 200) {
                assertThat(saved.get("name")).isEqualTo("Edited");
            } else {
                assertThat(statuses.get(0)).isEqualTo(409);
                assertThat(saved.get("name")).isEqualTo("Draft " + round);
            }
        }
    }

    @Test
    void endingAndAssigningAtOnceNeverLeavesARoomOnAnEndedPackage() throws Exception {
        for (int round = 0; round < 5; round++) {
            clean();
            String id = createPackage(providerA, "Race " + round, "10", false);

            runTogether(
                    () -> mvc.perform(as(providerA, post(BASE + "/packages/" + id + "/end")))
                            .andReturn().getResponse().getStatus(),
                    () -> assign(providerA, room101, id).andReturn().getResponse().getStatus());

            Integer roomsOnEndedPackages = jdbc.queryForObject("""
                    SELECT count(*) FROM room_policy r JOIN discount_package p ON p.package_id = r.package_id
                    WHERE p.status <> 'ACTIVE'""", Integer.class);
            assertThat(roomsOnEndedPackages).isZero();
        }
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

    /** Plays a newer room.upserted of providerA for the room: archived or live again. */
    private void archive(UUID room, long version, boolean archived) {
        owners.apply(room, providerA, version, !archived);
    }

    private void ownRoom(UUID provider, UUID room) {
        jdbc.update("INSERT INTO room_owner (room_id, provider_id, source_version) VALUES (?, ?, 1)", room, provider);
    }

    private int unassign(UUID provider, UUID room) throws Exception {
        return mvc.perform(as(provider, delete(BASE + "/rooms/" + room + "/package"))).andReturn().getResponse().getStatus();
    }

    /** Starts the calls at the same moment on two threads and returns their HTTP statuses in call order. */
    @SafeVarargs
    private static List<Integer> runTogether(Callable<Integer>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();
            for (Callable<Integer> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : futures) {
                statuses.add(f.get());
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    private static MockHttpServletRequestBuilder as(UUID provider, MockHttpServletRequestBuilder request) {
        return request.header(HEADER, provider.toString()).contentType(MediaType.APPLICATION_JSON);
    }

    private static String body(String name, String percent, boolean draft) {
        return "{\"name\":\"" + name + "\",\"discountPercent\":" + percent + ",\"draft\":" + draft + "}";
    }
}
