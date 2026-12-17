package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "account.registration.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@Testcontainers
class RegistrationFlowTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired TestRestTemplate rest;
    @Autowired @Qualifier("directoryDataSource") DataSource directory;
    @Autowired @Qualifier("shard1DataSource") DataSource shard1;
    @Autowired @Qualifier("shard2DataSource") DataSource shard2;
    @MockitoBean JavaMailSender mail;

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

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

    @Test
    void allocatesVietnamAndAustraliaAndActivatesOnlyOnce() {
        var vn = register(UUID.randomUUID(), form("VN", "VNHost@example.test", "+84901000101"));
        var au = register(UUID.randomUUID(), form("AU", "auhost@example.test", "+61400100101"));
        assertThat(vn.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(au.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        UUID vnId = id(vn);
        UUID auId = id(au);
        assertThat(status(shard1, vnId)).isEqualTo("PENDING_ACTIVATION");
        assertThat(status(shard2, auId)).isEqualTo("PENDING_ACTIVATION");
        assertThat(new JdbcTemplate(directory).queryForObject("""
                SELECT identifier_value FROM login_directory_entry WHERE account_id = ? AND identifier_type = 'EMAIL'
                """, String.class, vnId)).isEqualTo("vnhost@example.test");
        assertThat(new JdbcTemplate(shard1).queryForObject("SELECT password_hash FROM provider_account WHERE account_id = ?",
                String.class, vnId)).isNotBlank().isNotEqualTo("Example7!");

        Map<String, String> link = linkAt(2, 0);
        var wrongLink = new HashMap<>(link);
        wrongLink.put("token", "A".repeat(43));
        assertThat(post("/api/account/activate", null, wrongLink).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var preview = rest.getForEntity("/api/account/activate?accountId={accountId}&version={version}&token={token}",
                String.class, link);
        assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(preview.getBody()).contains("Activate account");
        assertThat(status(shard1, vnId)).isEqualTo("PENDING_ACTIVATION");
        assertThat(post("/api/account/activate", null, link).getBody().path("status").asText()).isEqualTo("ACTIVE");
        assertThat(post("/api/account/activate", null, link).getBody().path("status").asText()).isEqualTo("ALREADY_ACTIVE");
        assertThat(status(shard1, vnId)).isEqualTo("ACTIVE");
        assertThat(new JdbcTemplate(shard1).queryForObject(
                "SELECT version FROM provider_account WHERE account_id = ?", Long.class, vnId)).isEqualTo(2L);
    }

    @Test
    void concurrentSameAttemptCreatesOneAccountAndRejectsAChangedPayload() throws Exception {
        UUID key = UUID.randomUUID();
        var details = form("AU", "retryhost@example.test", "+61400100102");
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> register(key, details));
            var second = executor.submit(() -> register(key, details));
            var a = first.get(15, TimeUnit.SECONDS);
            var b = second.get(15, TimeUnit.SECONDS);
            assertThat(a.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(b.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(id(a)).isEqualTo(id(b));
            assertThat(new JdbcTemplate(shard2).queryForObject(
                    "SELECT count(*) FROM provider_account WHERE email = ?", Long.class, details.get("email"))).isEqualTo(1L);
        }
        verify(mail).send(any(SimpleMailMessage.class));
        details.put("address", "Changed address");
        var changed = register(key, details);
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(changed.getBody().at("/error/code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT");
    }

    @Test
    void reservesAnEmailAcrossShardsAndRollsBackADuplicatePhoneClaim() {
        assertThat(register(UUID.randomUUID(), form("VN", "claimed@example.test", "+84901000103"))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        var email = register(UUID.randomUUID(), form("AU", "CLAIMED@example.test", "+61400100103"));
        assertThat(email.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(email.getBody().at("/error/fieldErrors/0/field").asText()).isEqualTo("email");

        var phone = register(UUID.randomUUID(), form("AU", "unreserved@example.test", "+84901000103"));
        assertThat(phone.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(phone.getBody().at("/error/fieldErrors/0/field").asText()).isEqualTo("phone");
        assertThat(register(UUID.randomUUID(), form("AU", "unreserved@example.test", "+61400100103"))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(mail, times(2)).send(any(SimpleMailMessage.class));
    }

    @Test
    void validatesSevenFieldsAndReportsUnknownCountryAndExtraFields() {
        var invalid = Map.of("companyName", "", "address", "", "countryOfResidence", "123",
                "email", "bad@example", "phone", "+99912345", "password", "lowercase", "confirmPassword", "different");
        var response = register(UUID.randomUUID(), invalid);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().at("/error/fieldErrors")).hasSize(7);

        var unknown = register(UUID.randomUUID(), form("ZZ", "unknown@example.test", "+84901000104"));
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unknown.getBody().at("/error/fieldErrors/0/field").asText()).isEqualTo("countryOfResidence");

        var extra = form("VN", "unknown@example.test", "+84901000104");
        extra.put("role", "ADMIN");
        assertThat(register(UUID.randomUUID(), extra).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(mail);
    }

    @Test
    void expiredLinkCannotActivateAndResendReusesTheRecordedRequest() {
        UUID accountId = id(register(UUID.randomUUID(), form("AU", "expired@example.test", "+61400100104")));
        Map<String, String> oldLink = linkAt(1, 0);
        var jdbc = new JdbcTemplate(shard2);
        assertThat(jdbc.queryForObject("""
                SELECT (expires_at - next_resend_at = interval '23 hours 59 minutes')
                  FROM activation_challenge WHERE account_id = ?
                """, Boolean.class, accountId)).isTrue();
        jdbc.update("""
                UPDATE activation_challenge
                   SET expires_at = now() - interval '1 minute', next_resend_at = now() - interval '1 minute'
                 WHERE account_id = ?
                """, accountId);
        assertThat(post("/api/account/activate", null, oldLink).getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(status(shard2, accountId)).isEqualTo("PENDING_ACTIVATION");

        UUID resendKey = UUID.randomUUID();
        var first = post("/api/account/resend-activation", resendKey, oldLink);
        var second = post("/api/account/resend-activation", resendKey, oldLink);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        var replacement = linkAt(2, 1);
        assertThat(replacement.get("version")).isEqualTo("2");
        assertThat(replacement.get("token")).isNotEqualTo(oldLink.get("token"));
        assertThat(post("/api/account/activate", null, oldLink).getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(post("/api/account/activate", null, replacement).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(status(shard2, accountId)).isEqualTo("ACTIVE");
    }

    @Test
    void retriesTheSameDeliveryAfterAnSmtpFailure() {
        doThrow(new MailSendException("SMTP unavailable")).doNothing().when(mail).send(any(SimpleMailMessage.class));
        UUID key = UUID.randomUUID();
        var details = form("VN", "smtp-retry@example.test", "+84901000106");
        assertThat(register(key, details).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        var retry = register(key, details);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        UUID accountId = id(retry);
        assertThat(status(shard1, accountId)).isEqualTo("PENDING_ACTIVATION");
        assertThat(new JdbcTemplate(shard1).queryForObject("""
                SELECT attempt_count FROM activation_send WHERE account_id = ? AND state = 'ACCEPTED'
                """, Integer.class, accountId)).isEqualTo(2);
        assertThat(linkAt(2, 1)).isEqualTo(linkAt(2, 0));
    }

    @Test
    void recoversReservedPlacementAfterAShardWriteFails() {
        UUID key = UUID.randomUUID();
        var form = form("AU", "shard-recovery@example.test", "+61400100107");
        var shard = new JdbcTemplate(shard2);
        var routing = new JdbcTemplate(directory);
        UUID accountId;

        // The constraint fails only this disposable test account's write.
        shard.execute("""
                ALTER TABLE provider_account ADD CONSTRAINT test_shard_failure
                CHECK (email <> 'shard-recovery@example.test')
                """);
        try {
            assertThat(register(key, form).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            accountId = routing.queryForObject("""
                    SELECT account_id FROM login_directory_entry
                     WHERE identifier_value = 'shard-recovery@example.test' AND state = 'RESERVED'
                    """, UUID.class);
            assertThat(accountId).isNotNull();
            assertThat(register(UUID.randomUUID(), form).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            verifyNoInteractions(mail);
        } finally {
            shard.execute("ALTER TABLE provider_account DROP CONSTRAINT test_shard_failure");
        }
        assertThat(id(register(key, form))).isEqualTo(accountId);
        assertThat(status(shard2, accountId)).isEqualTo("PENDING_ACTIVATION");
        assertThat(routing.queryForObject("SELECT status FROM account_placement WHERE account_id = ?",
                String.class, accountId)).isEqualTo("PLACED");
        verify(mail).send(any(SimpleMailMessage.class));
    }

    private Map<String, String> form(String country, String email, String phone) {
        return new HashMap<>(Map.of("companyName", "Test Stay", "address", "14 Studio Road",
                "countryOfResidence", country, "email", email, "phone", phone,
                "password", "Example7!", "confirmPassword", "Example7!"));
    }

    private ResponseEntity<JsonNode> register(UUID key, Map<String, String> body) {
        return post("/api/account/register", key, body);
    }

    private ResponseEntity<JsonNode> post(String path, UUID key, Map<String, String> body) {
        var headers = new HttpHeaders();
        if (key != null) headers.set("Idempotency-Key", key.toString());
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private Map<String, String> linkAt(int messages, int index) {
        var capture = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail, times(messages)).send(capture.capture());
        String link = capture.getAllValues().get(index).getText().lines().filter(line -> line.startsWith("http"))
                .findFirst().orElseThrow();
        return UriComponentsBuilder.fromUriString(link).build().getQueryParams().toSingleValueMap();
    }

    private static UUID id(ResponseEntity<JsonNode> response) {
        return UUID.fromString(response.getBody().path("accountId").asText());
    }

    private static String status(DataSource source, UUID accountId) {
        return new JdbcTemplate(source).queryForObject(
                "SELECT account_status FROM provider_account WHERE account_id = ?", String.class, accountId);
    }
}
