package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** M2-28b: PATCH /api/v1/providers/me/profile with a test repository, a stale version and a repeated key. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Testcontainers
class ProfileEditTest {
    private static final String PROFILE = "/api/v1/providers/me/profile";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired ProfileService profiles;
    @Autowired @Qualifier("directoryDataSource") DataSource directory;
    @Autowired @Qualifier("shard1DataSource") DataSource shard1;
    @Autowired @Qualifier("shard2DataSource") DataSource shard2;
    @MockitoBean JavaMailSender mail;

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        Map.of("directory", "account_directory", "shard1", "account_shard_1", "shard2", "account_shard_2")
                .forEach((setting, name) -> {
                    String prefix = "account.database." + setting;
                    registry.add(prefix + ".url", () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":"
                            + POSTGRES.getMappedPort(5432) + "/" + name);
                    registry.add(prefix + ".username", POSTGRES::getUsername);
                    registry.add(prefix + ".password", POSTGRES::getPassword);
                });
    }

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @Test
    void savesPermittedFieldsAndRaisesTheVersion() {
        UUID id = seed("SERVING", "+84901000301");

        var response = patch(id, "1", UUID.randomUUID(), """
                {"companyName": " Sunrise Company Ltd ", "addressLine": "9 Nguyen Hue", "city": "Ho Chi Minh City",
                 "category": "HOMESTAY"}""");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        JsonNode body = response.getBody();
        assertThat(body.path("version").asLong()).isEqualTo(2);
        assertThat(body.path("companyName").asText()).isEqualTo("Sunrise Company Ltd");
        assertThat(body.path("addressLine").asText()).isEqualTo("9 Nguyen Hue");
        assertThat(body.path("city").asText()).isEqualTo("Ho Chi Minh City");
        assertThat(body.path("category").asText()).isEqualTo("HOMESTAY");
        assertThat(body.path("phoneNumber").asText()).isEqualTo("901000301");
        assertThat(get(id)).isEqualTo(body);
    }

    @Test
    void refusesAStaleVersionAndKeepsTheSavedValues() {
        UUID id = seed("SERVING", "+84901000302");
        assertThat(patch(id, "1", UUID.randomUUID(), "{\"city\": \"Hue\"}").getStatusCode()).isEqualTo(HttpStatus.OK);

        var stale = patch(id, "1", UUID.randomUUID(), "{\"city\": \"Da Nang\"}");

        assertThat(stale.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(stale)).isEqualTo("VERSION_CONFLICT");
        assertThat(get(id).path("city").asText()).isEqualTo("Hue");
        assertThat(get(id).path("version").asLong()).isEqualTo(2);
    }

    @Test
    void appliesARepeatedKeyOnlyOnce() {
        UUID id = seed("SERVING", "+84901000303");
        UUID key = UUID.randomUUID();
        String edit = "{\"companyName\": \"Once Only Inn\"}";

        var first = patch(id, "1", key, edit);
        var repeat = patch(id, "1", key, edit);
        // Even after a later edit moved the version on, the repeat answers with the first result.
        assertThat(patch(id, "2", UUID.randomUUID(), "{\"city\": \"Hue\"}").getStatusCode()).isEqualTo(HttpStatus.OK);
        var lateRepeat = patch(id, "1", key, edit);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(repeat.getBody()).isEqualTo(first.getBody());
        assertThat(lateRepeat.getBody()).isEqualTo(first.getBody());
        assertThat(edits(id)).isEqualTo(2);
        assertThat(get(id).path("version").asLong()).isEqualTo(3);

        var changedBody = patch(id, "1", key, "{\"companyName\": \"Something Else\"}");
        assertThat(changedBody.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(changedBody)).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(get(id).path("companyName").asText()).isEqualTo("Once Only Inn");
    }

    @Test
    void aLateRepeatOfAPhoneChangeDoesNotBringTheOldNumberBack() {
        UUID id = seed("SERVING", "+84901000320");
        UUID first = UUID.randomUUID();
        String toB = phoneEdit("901000321");

        var original = patch(id, "1", first, toB);
        assertThat(patch(id, "2", UUID.randomUUID(), phoneEdit("901000322")).getStatusCode()).isEqualTo(HttpStatus.OK);
        var lateRepeat = patch(id, "1", first, toB);

        assertThat(lateRepeat.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(lateRepeat.getBody()).isEqualTo(original.getBody());
        assertThat(phones(id)).containsExactly("+84901000322:CURRENT");
        assertThat(new JdbcTemplate(shard1).queryForObject("SELECT phone FROM provider_account WHERE account_id = ?",
                String.class, id)).isEqualTo("+84901000322");
        // The current number stays taken.
        UUID other = seed("SERVING", "+84901000323");
        assertThat(code(patch(other, "1", UUID.randomUUID(), phoneEdit("901000322")))).isEqualTo("PHONE_ALREADY_USED");
    }

    @Test
    void aRepeatReturnsTheFirstResponseAfterItsNumberMovedToAnotherAccount() {
        UUID id = seed("SERVING", "+84901000324");
        UUID first = UUID.randomUUID();
        String toB = phoneEdit("901000325");

        var original = patch(id, "1", first, toB);
        assertThat(patch(id, "2", UUID.randomUUID(), phoneEdit("901000326")).getStatusCode()).isEqualTo(HttpStatus.OK);
        UUID other = seed("SERVING", "+84901000327");
        assertThat(patch(other, "1", UUID.randomUUID(), toB).getStatusCode()).isEqualTo(HttpStatus.OK);

        var repeat = patch(id, "1", first, toB);

        assertThat(repeat.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(repeat.getBody()).isEqualTo(original.getBody());
        assertThat(owner("+84901000325")).isEqualTo(other);
        assertThat(phones(id)).containsExactly("+84901000326:CURRENT");
    }

    @Test
    void reusingAKeyWithAnotherPhoneLeavesThatNumberFree() {
        UUID id = seed("SERVING", "+84901000328");
        UUID key = UUID.randomUUID();
        assertThat(patch(id, "1", key, phoneEdit("901000329")).getStatusCode()).isEqualTo(HttpStatus.OK);

        var reused = patch(id, "1", key, phoneEdit("901000330"));

        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(reused)).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(owner("+84901000330")).isNull();
        assertThat(phones(id)).containsExactly("+84901000329:CURRENT");
        UUID other = seed("SERVING", "+84901000331");
        assertThat(patch(other, "1", UUID.randomUUID(), phoneEdit("901000330")).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void concurrentRepeatsOfOneKeySaveOnce() throws Exception {
        UUID id = seed("SERVING", "+84901000304");
        UUID key = UUID.randomUUID();
        Callable<ResponseEntity<JsonNode>> send = () -> patch(id, "1", key, "{\"city\": \"Hoi An\"}");

        List<ResponseEntity<JsonNode>> responses;
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures = pool.invokeAll(List.of(send, send, send, send), 30, TimeUnit.SECONDS);
            responses = futures.stream().map(future -> {
                try {
                    return future.get();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).toList();
        }

        assertThat(responses).allSatisfy(response -> {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody().path("version").asLong()).isEqualTo(2);
        });
        assertThat(edits(id)).isEqualTo(1);
    }

    @Test
    void acceptsOnlyThePermittedFields() {
        UUID id = seed("SERVING", "+84901000305");

        var email = patch(id, "1", UUID.randomUUID(), "{\"email\": \"new@example.test\", \"city\": \"Hue\"}");
        assertThat(email.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(code(email)).isEqualTo("FIELD_NOT_EDITABLE");
        assertThat(fields(email)).containsExactly("email");

        var invalid = patch(id, "1", UUID.randomUUID(), """
                {"category": "CASTLE", "companyName": "  ", "phoneNumber": "901000399", "nickname": "x"}""");
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(code(invalid)).isEqualTo("VALIDATION_ERROR");
        assertThat(fields(invalid)).containsExactlyInAnyOrder("body", "companyName", "category", "phone");

        var badPhone = patch(id, "1", UUID.randomUUID(), "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"9010-00\"}");
        assertThat(fields(badPhone)).containsExactly("phone");
        assertThat(code(patch(id, "1", UUID.randomUUID(), "{}"))).isEqualTo("VALIDATION_ERROR");
        assertThat(code(patch(id, "1", UUID.randomUUID(), "{\"countryOfResidence\": \"ZZ\"}"))).isEqualTo("VALIDATION_ERROR");

        assertThat(get(id).path("version").asLong()).isEqualTo(1);
    }

    @Test
    void needsTheCallerTheVersionAndAKey() {
        UUID id = seed("SERVING", "+84901000306");

        assertThat(send(null, "1", UUID.randomUUID().toString(), "{\"city\": \"Hue\"}").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        var noVersion = send(id.toString(), null, UUID.randomUUID().toString(), "{\"city\": \"Hue\"}");
        assertThat(noVersion.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_REQUIRED);
        assertThat(code(noVersion)).isEqualTo("VERSION_REQUIRED");
        var noKey = send(id.toString(), "1", null, "{\"city\": \"Hue\"}");
        assertThat(noKey.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(fields(noKey)).containsExactly("Idempotency-Key");
        assertThat(send(id.toString(), "\"1\"", UUID.randomUUID().toString(), "{\"city\": \"Hue\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void movesTheSignInPhoneAndRefusesOneUsedByAnotherAccount() {
        UUID id = seed("SERVING", "+84901000307");
        seed("SERVING", "+84901000308");

        var taken = patch(id, "1", UUID.randomUUID(), "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"901000308\"}");
        assertThat(taken.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(taken)).isEqualTo("PHONE_ALREADY_USED");
        assertThat(fields(taken)).containsExactly("phone");

        var moved = patch(id, "1", UUID.randomUUID(), "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"901000377\"}");
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(moved.getBody().path("phoneNumber").asText()).isEqualTo("901000377");
        assertThat(phones(id)).containsExactly("+84901000377:CURRENT");
        assertThat(owner("+84901000307")).isNull();
    }

    @Test
    void storesTheNumberWithoutTheTrunkZeroSoItMatchesSignIn() {
        UUID id = seed("SERVING", "+84901000314");
        seed("SERVING", "+84901000315");

        var saved = patch(id, "1", UUID.randomUUID(), "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"0914000377\"}");

        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(saved.getBody().path("phoneNumber").asText()).isEqualTo("914000377");
        assertThat(new JdbcTemplate(shard1).queryForObject("SELECT phone FROM provider_account WHERE account_id = ?",
                String.class, id)).isEqualTo("+84914000377");
        assertThat(phones(id)).containsExactly("+84914000377:CURRENT");
        // The other account's number with a 0 in front is still the same number.
        var taken = patch(id, "2", UUID.randomUUID(), "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"0901000315\"}");
        assertThat(code(taken)).isEqualTo("PHONE_ALREADY_USED");
    }

    @Test
    void releasesTheNewPhoneWhenTheEditIsRefused() {
        UUID id = seed("SERVING", "+84901000309");

        var stale = patch(id, "7", UUID.randomUUID(), "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"901000388\"}");

        assertThat(code(stale)).isEqualTo("VERSION_CONFLICT");
        assertThat(phones(id)).containsExactly("+84901000309:CURRENT");
        assertThat(owner("+84901000388")).isNull();
    }

    @Test
    void refusesACountryOnAnotherShardUntilAccountMovesExist() {
        UUID id = seed("SERVING", "+84901000310");

        var move = patch(id, "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}");
        assertThat(move.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(move)).isEqualTo("ACCOUNT_MOVE_NOT_AVAILABLE");
        assertThat(get(id).path("countryOfResidence").asText()).isEqualTo("VN");

        assertThat(patch(id, "1", UUID.randomUUID(), "{\"countryOfResidence\": \"vn\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void refusesEditsWhileTheAccountIsFenced() {
        UUID id = seed("FENCED", "+84901000311");

        var fenced = patch(id, "1", UUID.randomUUID(), "{\"city\": \"Hue\"}");

        assertThat(fenced.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
        assertThat(code(fenced)).isEqualTo("ACCOUNT_MIGRATING");
        assertThat(fenced.getBody().path("error").path("retryable").asBoolean()).isTrue();
    }

    @Test
    void recoveryFinishesSavedPhoneChangesAndReleasesOthers() {
        UUID saved = seed("SERVING", "+84901000312");
        UUID abandoned = seed("SERVING", "+84901000313");
        // As if each request stopped after reserving: one after the shard saved the number, one before.
        new JdbcTemplate(shard1).update("UPDATE provider_account SET phone = '+84901000366' WHERE account_id = ?", saved);
        reserveOld(saved, "+84901000366");
        reserveOld(abandoned, "+84901000355");

        profiles.recoverPhoneChanges();

        assertThat(phones(saved)).containsExactly("+84901000366:CURRENT");
        assertThat(phones(abandoned)).containsExactly("+84901000313:CURRENT");
    }

    private ResponseEntity<JsonNode> patch(UUID id, String version, UUID key, String body) {
        return send(id.toString(), version, key.toString(), body);
    }

    private ResponseEntity<JsonNode> send(String providerId, String version, String key, String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (providerId != null) headers.set(ProfileController.PROVIDER_HEADER, providerId);
        if (version != null) headers.set("If-Match", version);
        if (key != null) headers.set("Idempotency-Key", key);
        return rest.exchange(PROFILE, HttpMethod.PATCH, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode get(UUID id) {
        var headers = new HttpHeaders();
        headers.set(ProfileController.PROVIDER_HEADER, id.toString());
        return rest.exchange(PROFILE, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class).getBody();
    }

    private static String code(ResponseEntity<JsonNode> response) {
        return response.getBody().path("error").path("code").asText();
    }

    private static List<String> fields(ResponseEntity<JsonNode> response) {
        var fields = new java.util.ArrayList<String>();
        response.getBody().path("error").path("fieldErrors").forEach(error -> fields.add(error.path("field").asText()));
        return fields;
    }

    private static String phoneEdit(String number) {
        return "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"" + number + "\"}";
    }

    private int edits(UUID id) {
        return new JdbcTemplate(shard1).queryForObject("SELECT count(*) FROM profile_edit WHERE account_id = ?",
                Integer.class, id);
    }

    private List<String> phones(UUID id) {
        return new JdbcTemplate(directory).queryForList("""
                SELECT identifier_value || ':' || state FROM login_directory_entry
                 WHERE account_id = ? AND identifier_type = 'PHONE' ORDER BY identifier_value
                """, String.class, id);
    }

    private UUID owner(String phone) {
        return new JdbcTemplate(directory).query("""
                SELECT account_id FROM login_directory_entry WHERE identifier_type = 'PHONE' AND identifier_value = ?
                """, (rs, row) -> rs.getObject("account_id", UUID.class), phone).stream().findFirst().orElse(null);
    }

    private void reserveOld(UUID id, String phone) {
        new JdbcTemplate(directory).update("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state, change_id,
                                                   reserved_at)
                VALUES ('PHONE', ?, ?, 'RESERVED', ?, now() - interval '10 minutes')
                """, phone, id, UUID.randomUUID());
    }

    /** An active VN account on shard 1 with its email and phone in the directory, as registration leaves it. */
    private UUID seed(String guardMode, String phone) {
        UUID accountId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        String email = accountId + "@example.test";
        var dir = new JdbcTemplate(directory);
        dir.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status)
                VALUES (?, 'seed', 'LOCAL', 'COMPLETE')
                """, attemptId);
        dir.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, 1, ?, 'PLACED')
                """, accountId, attemptId);
        dir.update("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state)
                VALUES ('EMAIL', ?, ?, 'CURRENT'), ('PHONE', ?, ?, 'CURRENT')
                """, email, accountId, phone, accountId);
        var shard = new JdbcTemplate(shard1);
        shard.update("""
                INSERT INTO provider_account (account_id, company_name, address, country_of_residence, email, phone,
                                              auth_method, password_hash, account_status)
                VALUES (?, 'Sunrise Homestay', '12 Le Loi, District 1', 'VN', ?, ?, 'LOCAL', 'seeded-hash', 'ACTIVE')
                """, accountId, email, phone);
        shard.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, ?)", accountId, guardMode);
        return accountId;
    }
}
