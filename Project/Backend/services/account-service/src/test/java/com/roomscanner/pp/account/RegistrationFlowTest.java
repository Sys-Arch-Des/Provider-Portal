package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import jakarta.mail.MessagingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailAuthenticationException;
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
@ExtendWith(OutputCaptureExtension.class)
class RegistrationFlowTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired TestRestTemplate rest;
    @Autowired RegistrationService registration;
    @Autowired RegistrationSecrets secrets;
    @Autowired ProviderProfileEvents profileEvents;
    @Autowired CredentialLookup credentials;
    @Autowired ObjectMapper json;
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
    void registrationAndActivationGatePasswordVerificationOnTheRecordedShard() {
        String email = "activation-gate@example.test";
        String phone = "+12025551501";
        var response = register(UUID.randomUUID(), form("US", "Activation-Gate@EXAMPLE.TEST", phone));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        UUID accountId = id(response);
        assertThat(credentials.verify(email, "Example7!")).isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(credentials.verify(phone, "Example7!")).isEqualTo(CredentialLookup.Rejected.INSTANCE);

        var activation = post("/api/account/activate", null, linkAt(1, 0));
        assertThat(activation.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(activation.getBody().path("status").asText()).isEqualTo("ACTIVE");

        var expected = new CredentialLookup.Authenticated(
                new LoginRouteResolver.Route(accountId, "shard-2"), "RECEPTIONIST");
        assertThat(credentials.verify(email, "Example7!")).isEqualTo(expected);
        assertThat(credentials.verify(phone, "Example7!")).isEqualTo(expected);
    }

    @Test
    void refusesACountryOutsideTheSquadsPair() {
        var response = register(UUID.randomUUID(), form("AU", "outside-pair@example.test", "+12025550199"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().path("error").path("fieldErrors").path(0).path("field").asText())
                .isEqualTo("countryOfResidence");
    }

    @Test
    void allocatesVietnamAndUnitedStatesAndActivatesOnlyOnce() {
        var vn = register(UUID.randomUUID(), form("VN", "VNHost@example.test", "+84901000101"));
        var us = register(UUID.randomUUID(), form("US", "ushost@example.test", "+12025550101"));
        assertThat(vn.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(us.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        UUID vnId = id(vn);
        UUID usId = id(us);
        assertThat(status(shard1, vnId)).isEqualTo("PENDING_ACTIVATION");
        assertThat(status(shard2, usId)).isEqualTo("PENDING_ACTIVATION");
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
        var details = form("US", "retryhost@example.test", "+12025550102");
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
    void storesTheCanonicalPhoneSoATrunkZeroCannotRegisterTwice() {
        UUID id = id(register(UUID.randomUUID(), form("VN", "trunk-zero@example.test", "+840914000001")));

        assertThat(new JdbcTemplate(shard1).queryForObject("SELECT phone FROM provider_account WHERE account_id = ?",
                String.class, id)).isEqualTo("+84914000001");
        assertThat(new JdbcTemplate(directory).queryForObject("""
                SELECT identifier_value FROM login_directory_entry WHERE account_id = ? AND identifier_type = 'PHONE'
                """, String.class, id)).isEqualTo("+84914000001");
        var same = register(UUID.randomUUID(), form("VN", "same-number@example.test", "+84914000001"));
        assertThat(same.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(same.getBody().at("/error/fieldErrors/0/field").asText()).isEqualTo("phone");
    }

    @Test
    void reservesAnEmailAcrossShardsAndRollsBackADuplicatePhoneClaim() {
        assertThat(register(UUID.randomUUID(), form("VN", "claimed@example.test", "+84901000103"))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        var email = register(UUID.randomUUID(), form("US", "CLAIMED@example.test", "+12025550103"));
        assertThat(email.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(email.getBody().at("/error/fieldErrors/0/field").asText()).isEqualTo("email");

        var phone = register(UUID.randomUUID(), form("US", "unreserved@example.test", "+84901000103"));
        assertThat(phone.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(phone.getBody().at("/error/fieldErrors/0/field").asText()).isEqualTo("phone");
        assertThat(register(UUID.randomUUID(), form("US", "unreserved@example.test", "+12025550103"))
                .getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(mail, times(2)).send(any(SimpleMailMessage.class));
    }

    @Test
    void validatesSevenFieldsAndReportsUnknownCountryAndExtraFields() {
        var invalid = Map.of("companyName", "", "address", "", "countryOfResidence", "123",
                "email", "bad@example", "phone", "+99912345", "password", "lowercase", "confirmPassword", "different");
        var response = register(UUID.randomUUID(), invalid);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().at("/error/fieldErrors"))
                .extracting(error -> error.path("field").asText())
                .containsExactlyInAnyOrder("companyName", "address", "countryOfResidence", "email", "phone",
                        "password", "confirmPassword");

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
        UUID accountId = id(register(UUID.randomUUID(), form("US", "expired@example.test", "+12025550104")));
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
    void theLogTellsARefusedMailPasswordFromAnUnreachableServer(CapturedOutput output) {
        var noAnswer = new MessagingException("mail-log@example.test", new SocketTimeoutException("Read timed out"));
        doThrow(new MailAuthenticationException("535 refused for mail-log@example.test"))
                .doThrow(new MailSendException(Map.of(new SimpleMailMessage(), noAnswer)))
                .when(mail).send(any(SimpleMailMessage.class));
        UUID key = UUID.randomUUID();
        var details = form("VN", "mail-log@example.test", "+84901000120");
        assertThat(register(key, details).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(output).contains("was not sent: MailAuthenticationException\n");
        assertThat(register(key, details).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(output).contains("was not sent: MailSendException, SocketTimeoutException")
                .doesNotContain("mail-log@example.test");
    }

    @Test
    void recoversReservedPlacementAfterAShardWriteFails() {
        UUID key = UUID.randomUUID();
        var form = form("US", "shard-recovery@example.test", "+12025550107");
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

    @Test
    void backgroundRecoveryReleasesAbandonedClaimsAndFencesDelayedCreate() {
        UUID key = UUID.randomUUID();
        var form = form("US", "abandoned-recovery@example.test", "+12025550108");
        Reserved reservation = reserveWithFailedShardWrite(key, form, shard2);
        var routing = new JdbcTemplate(directory);

        registration.recoverRegistrations();
        assertThat(routing.queryForObject("SELECT status FROM account_placement WHERE account_id = ?",
                String.class, reservation.accountId())).isEqualTo("RESERVED");

        age(reservation);
        registration.recoverRegistrations();
        assertThat(routing.queryForObject("SELECT count(*) FROM account_placement WHERE account_id = ?",
                Integer.class, reservation.accountId())).isZero();
        assertThat(routing.queryForObject("SELECT count(*) FROM login_directory_entry WHERE account_id = ?",
                Integer.class, reservation.accountId())).isZero();
        assertThat(routing.queryForObject("""
                SELECT status FROM registration_attempt WHERE attempt_id = ? AND accepted_fields IS NULL
                """, String.class, reservation.attemptId())).isEqualTo("CANCELLED");
        assertThat(new JdbcTemplate(shard2).queryForObject("""
                SELECT outcome FROM shard_registration_outcome WHERE attempt_id = ? AND account_id = ?
                """, String.class, reservation.attemptId(), reservation.accountId())).isEqualTo("CANCELLED");

        var retry = register(key, form);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(retry.getBody().at("/error/code").asText()).isEqualTo("REGISTRATION_ATTEMPT_EXPIRED");
        var delayed = new AccountShard(shard2, secrets, mail, URI.create("http://localhost"), "demo@example.test",
                profileEvents);
        assertThatThrownBy(() -> delayed.create(reservation.attemptId(), reservation.accountId(),
                RegistrationForm.parse(json.valueToTree(form)))).isInstanceOfSatisfying(RegistrationFailure.class,
                        failure -> assertThat(failure.code).isEqualTo("REGISTRATION_ATTEMPT_EXPIRED"));
        assertThat(id(register(UUID.randomUUID(), form))).isNotEqualTo(reservation.accountId());
        verify(mail).send(any(SimpleMailMessage.class));
    }

    @Test
    void backgroundRecoveryFinalizesCommittedShardAccountAndSendsQueuedEmailOnce() {
        UUID key = UUID.randomUUID();
        var form = form("VN", "commit-recovery@example.test", "+84901000109");
        var routing = new JdbcTemplate(directory);
        var shard = new JdbcTemplate(shard1);

        routing.execute("""
                ALTER TABLE account_placement ADD CONSTRAINT test_directory_failure
                CHECK (status <> 'PLACED') NOT VALID
                """);
        try {
            assertThat(register(key, form).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        } finally {
            routing.execute("ALTER TABLE account_placement DROP CONSTRAINT test_directory_failure");
        }
        Reserved reservation = reservation(form.get("email"));
        assertThat(status(shard1, reservation.accountId())).isEqualTo("PENDING_ACTIVATION");
        assertThat(shard.queryForObject("SELECT state FROM activation_send WHERE send_id = ?",
                String.class, reservation.attemptId())).isEqualTo("QUEUED");
        verifyNoInteractions(mail);

        age(reservation);
        shard.update("UPDATE activation_send SET created_at = now() - interval '16 minutes' WHERE send_id = ?",
                reservation.attemptId());
        registration.recoverRegistrations();
        registration.recoverRegistrations();
        assertThat(routing.queryForObject("SELECT status FROM account_placement WHERE account_id = ?",
                String.class, reservation.accountId())).isEqualTo("PLACED");
        assertThat(routing.queryForList("SELECT state FROM login_directory_entry WHERE account_id = ?",
                String.class, reservation.accountId())).containsExactly("CURRENT", "CURRENT");
        assertThat(shard.queryForObject("SELECT state FROM activation_send WHERE send_id = ?",
                String.class, reservation.attemptId())).isEqualTo("ACCEPTED");
        assertThat(id(register(key, form))).isEqualTo(reservation.accountId());
        verify(mail).send(any(SimpleMailMessage.class));
    }

    @Test
    void backgroundRecoveryKeepsClaimsWhenShardsCannotReportAnOutcome() {
        var vn = form("VN", "outage-recovery@example.test", "+84901000110");
        var us = form("US", "other-shard-recovery@example.test", "+12025550110");
        Reserved unreachable = reserveWithFailedShardWrite(UUID.randomUUID(), vn, shard1);
        Reserved healthy = reserveWithFailedShardWrite(UUID.randomUUID(), us, shard2);
        var routing = new JdbcTemplate(directory);
        var shard = new JdbcTemplate(shard1);
        age(unreachable);
        age(healthy);
        shard.execute("ALTER TABLE shard_registration_outcome RENAME TO test_unavailable_outcome");
        try {
            registration.recoverRegistrations();
            assertThat(routing.queryForList("SELECT state FROM login_directory_entry WHERE account_id = ?",
                    String.class, unreachable.accountId())).containsExactly("RESERVED", "RESERVED");
            assertThat(register(UUID.randomUUID(), vn).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(routing.queryForObject("SELECT count(*) FROM account_placement WHERE account_id = ?",
                    Integer.class, healthy.accountId())).isZero();
        } finally {
            shard.execute("ALTER TABLE test_unavailable_outcome RENAME TO shard_registration_outcome");
        }
        registration.recoverRegistrations();
        assertThat(id(register(UUID.randomUUID(), vn))).isNotEqualTo(unreachable.accountId());
    }

    @Test
    void backgroundRecoveryRetriesInitialEmailEvenAfterPlacementFinished() {
        doThrow(new MailSendException("SMTP unavailable")).doNothing().when(mail).send(any(SimpleMailMessage.class));
        var form = form("VN", "queued-recovery@example.test", "+84901000111");
        assertThat(register(UUID.randomUUID(), form).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        Reserved reservation = reservation(form.get("email"));
        var shard = new JdbcTemplate(shard1);
        shard.update("UPDATE activation_send SET created_at = now() - interval '2 minutes' WHERE send_id = ?",
                reservation.attemptId());
        registration.recoverRegistrations();
        assertThat(shard.queryForObject("SELECT state FROM activation_send WHERE send_id = ?",
                String.class, reservation.attemptId())).isEqualTo("ACCEPTED");
        assertThat(linkAt(2, 1)).isEqualTo(linkAt(2, 0));
    }

    private Reserved reserveWithFailedShardWrite(UUID key, Map<String, String> form, DataSource source) {
        var shard = new JdbcTemplate(source);
        shard.execute("""
                ALTER TABLE shard_registration_outcome ADD CONSTRAINT test_deny_creation
                CHECK (outcome <> 'CREATED') NOT VALID
                """);
        try {
            assertThat(register(key, form).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        } finally {
            shard.execute("ALTER TABLE shard_registration_outcome DROP CONSTRAINT test_deny_creation");
        }
        return reservation(form.get("email"));
    }

    private Reserved reservation(String email) {
        return new JdbcTemplate(directory).queryForObject("""
                SELECT p.account_id, p.registration_attempt_id
                  FROM account_placement p JOIN login_directory_entry e USING (account_id)
                 WHERE e.identifier_type = 'EMAIL' AND e.identifier_value = ?
                """, (rs, row) -> new Reserved(rs.getObject("account_id", UUID.class),
                rs.getObject("registration_attempt_id", UUID.class)), email);
    }

    private void age(Reserved reservation) {
        new JdbcTemplate(directory).update("""
                UPDATE account_placement SET reserved_at = now() - interval '16 minutes' WHERE account_id = ?
                """, reservation.accountId());
    }

    private record Reserved(UUID accountId, UUID attemptId) {}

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
        assertThat(link).startsWith("http://localhost:5173/activate?"); // the web portal's page, not the API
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
