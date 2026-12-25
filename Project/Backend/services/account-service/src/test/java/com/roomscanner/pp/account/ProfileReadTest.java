package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.JsonNode;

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
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mail.javamail.JavaMailSender;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** M2-28a: GET /api/v1/providers/me/profile and GET /api/v1/reference/countries against seeded shards, no login. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Testcontainers
class ProfileReadTest {
    private static final String PROFILE = "/api/v1/providers/me/profile";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired TestRestTemplate rest;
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
    void returnsTheSignedInLocalAccountFromItsShard() {
        UUID id = seed(1, "LOCAL", "ACTIVE", "SERVING", "VN", "Sunrise Homestay", "+84901000201", null);

        ResponseEntity<JsonNode> response = profile(id.toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        JsonNode body = response.getBody();
        assertThat(body.path("accountId").asText()).isEqualTo(id.toString());
        assertThat(body.path("version").asLong()).isEqualTo(1);
        assertThat(body.path("authType").asText()).isEqualTo("LOCAL");
        assertThat(body.path("ssoProvider").isNull()).isTrue();
        assertThat(body.path("email").asText()).isEqualTo(id + "@example.test");
        assertThat(body.path("companyName").asText()).isEqualTo("Sunrise Homestay");
        assertThat(body.path("phoneCountryCode").asText()).isEqualTo("+84");
        assertThat(body.path("phoneNumber").asText()).isEqualTo("901000201");
        assertThat(body.path("countryOfResidence").asText()).isEqualTo("VN");
        assertThat(body.path("addressLine").asText()).isEqualTo("12 Le Loi, District 1");
        assertThat(body.path("editableFields")).extracting(JsonNode::asText)
                .containsExactly("companyName", "phone", "countryOfResidence", "addressLine", "city", "category");
        // Nothing set yet: guests see the company name, the rest is null.
        assertThat(body.path("displayName").asText()).isEqualTo("Sunrise Homestay");
        for (String notSetYet : new String[] {"city", "category", "logo"}) {
            assertThat(body.has(notSetYet)).as(notSetYet).isTrue();
            assertThat(body.path(notSetYet).isNull()).as(notSetYet).isTrue();
        }
        assertThat(body.has("passwordHash")).isFalse();
        assertThat(body.toString()).doesNotContain("$2");
    }

    @Test
    void returnsTheStoredPublicProfileFields() {
        UUID id = seed(1, "LOCAL", "ACTIVE", "SERVING", "VN", "Sunrise Company Ltd", "+84901000206", null);
        new JdbcTemplate(shard1).update("""
                UPDATE provider_account
                   SET display_name = 'Sunrise Homestay', city = 'Ho Chi Minh City', category = 'HOMESTAY',
                       logo = '{"url": "https://cdn.example.test/logo.webp", "width": 256, "height": 256,
                                "sizeBytes": 18432}'::jsonb
                 WHERE account_id = ?
                """, id);

        JsonNode body = profile(id.toString()).getBody();

        assertThat(body.path("companyName").asText()).isEqualTo("Sunrise Company Ltd");
        assertThat(body.path("displayName").asText()).isEqualTo("Sunrise Homestay");
        assertThat(body.path("city").asText()).isEqualTo("Ho Chi Minh City");
        assertThat(body.path("category").asText()).isEqualTo("HOMESTAY");
        assertThat(body.path("logo").toString()).isEqualTo("""
                {"url":"https://cdn.example.test/logo.webp","width":256,"height":256,"sizeBytes":18432}""");
    }

    @Test
    void shardRejectsAnUnknownCategoryOrABlankCity() {
        UUID id = seed(1, "LOCAL", "ACTIVE", "SERVING", "VN", "Checked Inn", "+84901000207", null);
        var shard = new JdbcTemplate(shard1);

        assertThatThrownBy(() -> shard.update("UPDATE provider_account SET category = 'CASTLE' WHERE account_id = ?", id))
                .hasMessageContaining("ck_provider_account_category");
        assertThatThrownBy(() -> shard.update("UPDATE provider_account SET city = '  ' WHERE account_id = ?", id))
                .hasMessageContaining("ck_provider_account_city");
        assertThatThrownBy(() -> shard.update("UPDATE provider_account SET logo = '[]'::jsonb WHERE account_id = ?", id))
                .hasMessageContaining("ck_provider_account_logo");
    }

    @Test
    void readsOnlyTheShardTheDirectoryNames() {
        UUID id = seed(2, "LOCAL", "ACTIVE", "SERVING", "US", "Harbour Hotel", "+12125550201", null);
        // A stray copy on the other shard must never be served.
        insertAccount(shard1, id, "LOCAL", "ACTIVE", "SERVING", "VN", "Stale Copy", "+84901000299");

        JsonNode body = profile(id.toString()).getBody();

        assertThat(body.path("companyName").asText()).isEqualTo("Harbour Hotel");
        assertThat(body.path("phoneCountryCode").asText()).isEqualTo("+1");
        assertThat(body.path("phoneNumber").asText()).isEqualTo("2125550201");
    }

    @Test
    void namesTheSsoProviderForSsoAccounts() {
        UUID id = seed(1, "SSO", "ACTIVE", "SERVING", "VN", "Google Villa", "+84901000202", "https://accounts.google.com");

        JsonNode body = profile(id.toString()).getBody();

        assertThat(body.path("authType").asText()).isEqualTo("SSO");
        assertThat(body.path("ssoProvider").asText()).isEqualTo("GOOGLE");
    }

    @Test
    void keepsServingDuringAMoveFenceButNotAfterTheMove() {
        UUID fenced = seed(1, "LOCAL", "ACTIVE", "FENCED", "VN", "Fenced Inn", "+84901000203", null);
        UUID moved = seed(1, "LOCAL", "ACTIVE", "MOVED", "VN", "Moved Inn", "+84901000204", null);

        assertThat(profile(fenced.toString()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(errorCode(profile(moved.toString()))).isEqualTo("PROFILE_NOT_FOUND");
    }

    @Test
    void refusesCallersWithoutAnAccountAndHidesOtherAccounts() {
        UUID pending = seed(1, "LOCAL", "PENDING_ACTIVATION", "SERVING", "VN", "Pending Inn", "+84901000205", null);

        var missing = profile(null);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(errorCode(missing)).isEqualTo("UNAUTHENTICATED");
        assertThat(missing.getBody().path("error").path("retryable").asBoolean()).isFalse();
        assertThat(profile("not-a-uuid").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var unknown = profile(UUID.randomUUID().toString());
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(errorCode(unknown)).isEqualTo("PROFILE_NOT_FOUND");
        // Not active yet: answered exactly like an unknown ID, so existence is not revealed.
        assertThat(profile(pending.toString()).getBody()).isEqualTo(unknown.getBody());
    }

    @Test
    void listsTheSelectableCountriesWithDialCodesWithoutSignIn() {
        ResponseEntity<JsonNode> response = rest.getForEntity("/api/v1/reference/countries", JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("max-age=3600");
        assertThat(response.getBody().toString()).isEqualTo("""
                [{"code":"US","name":"United States","dialCode":"+1"},\
                {"code":"VN","name":"Vietnam","dialCode":"+84"}]""");
    }

    @Test
    void mapsIssuersAndSplitsPhones() {
        assertThat(ProfileService.ssoProvider("https://login.microsoftonline.com/tenant/v2.0")).isEqualTo("MICROSOFT");
        assertThat(ProfileService.ssoProvider("https://www.facebook.com")).isEqualTo("FACEBOOK");
        assertThat(ProfileService.ssoProvider("https://sso.example.test")).isNull();
        assertThat(ProfileService.split("+12025550123")).isEqualTo(new ProfileService.Phone("+1", "2025550123"));
        assertThat(ProfileService.split("+999")).isEqualTo(new ProfileService.Phone("", "999"));
        // Saved before registration normalised numbers: shown exactly as the directory holds it.
        assertThat(ProfileService.split("+840914000001")).isEqualTo(new ProfileService.Phone("+84", "0914000001"));
        assertThat(AccountIdentifiers.normalizePhone("+840914000001")).isEqualTo("+84914000001");
        assertThat(AccountIdentifiers.normalizePhone("+84914000001")).isEqualTo("+84914000001");
        assertThat(AccountIdentifiers.normalizePhone("+390612345678")).isEqualTo("+390612345678");
        assertThat(AccountIdentifiers.normalizePhone(" +840914000001 ")).isEqualTo("+84914000001");
        assertThat(AccountIdentifiers.normalizePhone("0914000001")).isEqualTo("0914000001");
    }

    private ResponseEntity<JsonNode> profile(String providerId) {
        var headers = new HttpHeaders();
        if (providerId != null) headers.set(ProfileController.PROVIDER_HEADER, providerId);
        return rest.exchange(PROFILE, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private static String errorCode(ResponseEntity<JsonNode> response) {
        return response.getBody().path("error").path("code").asText();
    }

    /** Places an account in the directory and writes it to the given shard, as a finished registration would. */
    private UUID seed(int shardId, String authMethod, String status, String guardMode, String country,
                      String companyName, String phone, String ssoIssuer) {
        UUID accountId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        var dir = new JdbcTemplate(directory);
        dir.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status, sso_issuer, sso_subject)
                VALUES (?, 'seed', ?, 'COMPLETE', ?, ?)
                """, attemptId, authMethod, ssoIssuer, ssoIssuer == null ? null : "subject-" + accountId);
        dir.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, ?, ?, 'PLACED')
                """, accountId, shardId, attemptId);
        if (ssoIssuer != null) {
            dir.update("INSERT INTO sso_identity (issuer, subject, account_id) VALUES (?, ?, ?)",
                    ssoIssuer, "subject-" + accountId, accountId);
        }
        insertAccount(shardId == 1 ? shard1 : shard2, accountId, authMethod, status, guardMode, country,
                companyName, phone);
        return accountId;
    }

    private static void insertAccount(DataSource shard, UUID accountId, String authMethod, String status,
                                      String guardMode, String country, String companyName, String phone) {
        var jdbc = new JdbcTemplate(shard);
        jdbc.update("""
                INSERT INTO provider_account (account_id, company_name, address, country_of_residence, email, phone,
                                              auth_method, password_hash, account_status)
                VALUES (?, ?, '12 Le Loi, District 1', ?, ?, ?, ?, ?, ?)
                """, accountId, companyName, country, accountId + "@example.test", phone, authMethod,
                "LOCAL".equals(authMethod) ? "$2a$10$seededhashseededhashseededhashseededhashseededhashse" : null,
                status);
        jdbc.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, ?)", accountId, guardMode);
    }
}
