package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** A mail server that takes long: every email waits until the test lets the server accept or refuse it. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "account.registration.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@Import(AccountFixtures.class)
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class SlowMailTest {
    private static final int MORE_THAN_THE_POOL = 15; // Hikari's default is 10 connections per database

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;
    @Autowired RegistrationService registration;
    @Autowired PasswordEncoder passwords;
    @Autowired ProviderProfileEvents profileEvents;
    @MockitoBean JavaMailSender mail;

    private final BlockingQueue<Email> arriving = new LinkedBlockingQueue<>();
    private final List<Email> arrived = new ArrayList<>();
    private final ExecutorService browsers = Executors.newCachedThreadPool();

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
    }

    @BeforeEach
    void holdEveryEmail() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        doAnswer(call -> {
            var email = new Email(call.getArgument(0), new CompletableFuture<>());
            arriving.add(email);
            try {
                return email.answer().get(60, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw e.getCause();
            }
        }).when(mail).send(any(SimpleMailMessage.class));
    }

    @AfterEach
    void letEveryEmailGo() {
        doNothing().when(mail).send(any(SimpleMailMessage.class));
        arrived.addAll(arriving);
        arrived.forEach(Email::accept);
        browsers.close();
    }

    @Test
    void waitingForTheMailServerUsesNoDatabaseConnection() throws Exception {
        var registrations = new ArrayList<CompletableFuture<ResponseEntity<JsonNode>>>();
        for (int i = 0; i < MORE_THAN_THE_POOL; i++) {
            registrations.add(registerInBackground(UUID.randomUUID(), form("many-" + i, 100 + i)));
        }
        var waiting = new ArrayList<Email>();
        for (int i = 0; i < MORE_THAN_THE_POOL; i++) waiting.add(nextEmail());

        // Another request on the same shard, while all of them wait.
        assertThat(activate(waiting.getFirst()).getBody().path("status").asText()).isEqualTo("ACTIVE");

        waiting.forEach(Email::accept);
        for (var registration : registrations) {
            assertThat(registration.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
    }

    @Test
    void theSameRequestAgainWaitsForTheEmailThatIsBeingSent() throws Exception {
        UUID key = UUID.randomUUID();
        var form = form("twice", 201);
        var first = registerInBackground(key, form);
        Email email = nextEmail();

        var second = registerInBackground(key, form);
        assertNoMoreEmails();
        assertThat(second).isNotDone();
        email.accept();

        assertThat(first.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(second.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(arriving).isEmpty();
        assertThat(send(form)).isEqualTo("ACCEPTED, 1 attempts");
    }

    @Test
    void theSameRequestAgainSendsTheSameLinkOnceTheFirstEmailFailed() throws Exception {
        UUID key = UUID.randomUUID();
        var form = form("fails-first", 202);
        var first = registerInBackground(key, form);
        Email refused = nextEmail();
        var second = registerInBackground(key, form);
        assertNoMoreEmails();

        refused.refuse();
        Email again = nextEmail();
        assertThat(again.link()).isEqualTo(refused.link());
        again.accept();

        assertThat(first.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(second.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(send(form)).isEqualTo("ACCEPTED, 2 attempts");
    }

    @Test
    void theSameRequestAgainIsAnsweredInTimeWhenTheFirstEmailTakesTooLong() throws Exception {
        UUID key = UUID.randomUUID();
        var form = form("too-long", 203);
        var first = registerInBackground(key, form);
        Email email = nextEmail();

        long start = System.nanoTime();
        var second = register(key, form);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(second.getBody().at("/error/retryable").asBoolean()).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));

        email.accept();
        assertThat(first.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(register(key, form).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(arriving).isEmpty();
    }

    /** The recovery job must leave an email alone that a request is sending, but not one whose sender stopped. */
    @Test
    void recoverySendsOnlyWhenTheSenderStopped(CapturedOutput output) throws Exception {
        var form = form("sender-stopped", 204);
        var first = registerInBackground(UUID.randomUUID(), form);
        Email lost = nextEmail();
        accounts.shard1.update("UPDATE activation_send SET created_at = now() - interval '2 minutes'"
                + " WHERE account_id = ?", lost.accountId());

        assertThat(accounts.shard1.queryForObject("""
                SELECT sending_until - now() BETWEEN interval '30 seconds' AND interval '1 minute'
                  FROM activation_send WHERE account_id = ?
                """, Boolean.class, lost.accountId())).as("the claim ends about a minute after it starts").isTrue();

        registration.recoverRegistrations();
        assertThat(arriving).isEmpty();
        assertThat(output).doesNotContain("Activation delivery is pending");

        accounts.shard1.update("UPDATE activation_send SET sending_until = now() WHERE account_id = ?",
                lost.accountId());
        var recovery = CompletableFuture.runAsync(registration::recoverRegistrations, browsers);
        Email again = nextEmail();
        assertThat(again.link()).isEqualTo(lost.link());
        again.accept();
        recovery.get(15, TimeUnit.SECONDS);
        assertThat(send(form)).isEqualTo("ACCEPTED, 2 attempts");

        // The first sender was only slow. Its failure must not queue the delivered email again.
        lost.refuse();
        assertThat(first.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(send(form)).isEqualTo("ACCEPTED, 2 attempts");
    }

    /** Nothing was sent, so the attempts must be left for when the key is back. */
    @Test
    void anEmailThatCannotBeWrittenUsesNoAttempt() throws Exception {
        UUID key = UUID.randomUUID();
        var form = form("wrong-key", 208);
        var first = registerInBackground(key, form);
        Email refused = nextEmail();
        refused.refuse();
        assertThat(first.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        UUID sendId = accounts.shard1.queryForObject("SELECT send_id FROM activation_send WHERE account_id = ?",
                UUID.class, refused.accountId());

        for (String wrong : List.of("", TestKeys.random())) {
            var misconfigured = new AccountShard(accounts.shard1.getDataSource(), new RegistrationSecrets(wrong, passwords),
                    mail, URI.create("http://localhost"), "demo@example.test", profileEvents);
            assertThatThrownBy(() -> misconfigured.deliver(refused.accountId(), sendId))
                    .isInstanceOf(RuntimeException.class);
        }
        assertThat(send(form)).isEqualTo("UNCERTAIN, 1 attempts");

        var retry = registerInBackground(key, form);
        Email again = nextEmail();
        assertThat(again.link()).isEqualTo(refused.link());
        again.accept();
        assertThat(retry.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    /** After a key change the links written with the old key cannot be read. Other providers must still get theirs. */
    @Test
    void anEmailThatCannotBeReadDoesNotStopTheRecoveryJob() throws Exception {
        for (int number = 209; number <= 210; number++) {
            var failed = registerInBackground(UUID.randomUUID(), form("changed-key-" + number, number));
            nextEmail().refuse();
            assertThat(failed.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }
        // The job takes them in this order.
        List<UUID> waiting = accounts.shard1.queryForList("""
                SELECT s.account_id FROM activation_send s JOIN provider_account a USING (account_id)
                 WHERE a.email LIKE 'changed-key-%' ORDER BY s.send_id
                """, UUID.class);
        UUID unreadable = waiting.getFirst();
        accounts.shard1.update("UPDATE activation_challenge SET encrypted_message = sha256(encrypted_message)"
                + " WHERE account_id = ?", unreadable);
        accounts.shard1.update("""
                UPDATE activation_send SET created_at = now() - interval '2 minutes' WHERE account_id IN (?, ?)
                """, waiting.toArray());

        try {
            var recovery = CompletableFuture.runAsync(registration::recoverRegistrations, browsers);
            Email good = nextEmail();
            assertThat(good.accountId()).isEqualTo(waiting.getLast());
            good.accept();
            recovery.get(15, TimeUnit.SECONDS);
            assertThat(accounts.shard1.queryForObject(
                    "SELECT state || ', ' || attempt_count FROM activation_send WHERE account_id = ?",
                    String.class, unreadable)).isEqualTo("UNCERTAIN, 1");
        } finally {
            // Otherwise the recovery job tries it again in the other tests.
            accounts.shard1.update("UPDATE activation_send SET state = 'RETIRED' WHERE account_id = ?", unreadable);
        }
    }

    @Test
    void aLateFailureDoesNotEndTheNewerAttempt() throws Exception {
        UUID key = UUID.randomUUID();
        var form = form("late-failure", 205);
        var first = registerInBackground(key, form);
        Email slow = nextEmail();
        accounts.shard1.update("UPDATE activation_send SET sending_until = now() WHERE account_id = ?",
                slow.accountId());
        var second = registerInBackground(key, form);
        Email newer = nextEmail();

        slow.refuse();
        assertThat(first.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        var third = registerInBackground(key, form);
        assertNoMoreEmails();

        newer.accept();
        assertThat(second.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(third.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    @Test
    void aLateAcceptanceCountsEvenIfTheNewerAttemptFails() throws Exception {
        UUID key = UUID.randomUUID();
        var form = form("late-acceptance", 207);
        var first = registerInBackground(key, form);
        Email slow = nextEmail();
        accounts.shard1.update("UPDATE activation_send SET sending_until = now() WHERE account_id = ?",
                slow.accountId());
        var second = registerInBackground(key, form);
        Email newer = nextEmail();

        slow.accept();
        assertThat(first.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        newer.refuse();
        assertThat(second.get(15, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(send(form)).isEqualTo("ACCEPTED, 2 attempts");
    }

    /** The mail server delivers the email and then takes long to say so, or never does. */
    @Test
    void anAccountActivatedWhileTheMailServerIsStillAnsweringNeedsNoMoreEmail() throws Exception {
        UUID key = UUID.randomUUID();
        var form = form("activated-early", 206);
        var first = registerInBackground(key, form);
        Email email = nextEmail();
        assertThat(activate(email).getStatusCode()).isEqualTo(HttpStatus.OK);

        email.refuse();

        var answer = first.get(15, TimeUnit.SECONDS);
        assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(answer.getBody().path("status").asText()).isEqualTo("ACTIVE");
        assertThat(send(form)).isEqualTo("RETIRED, 1 attempts");
        assertThat(arriving).isEmpty();
    }

    private Email nextEmail() throws InterruptedException {
        Email email = arriving.poll(15, TimeUnit.SECONDS);
        assertThat(email).as("an email that reaches the mail server").isNotNull();
        arrived.add(email);
        return email;
    }

    private void assertNoMoreEmails() throws InterruptedException {
        assertThat(arriving.poll(1, TimeUnit.SECONDS)).isNull();
    }

    private String send(Map<String, String> form) {
        return accounts.shard1.queryForObject("""
                SELECT s.state || ', ' || s.attempt_count || ' attempts'
                  FROM activation_send s JOIN provider_account a USING (account_id) WHERE a.email = ?
                """, String.class, form.get("email"));
    }

    private CompletableFuture<ResponseEntity<JsonNode>> registerInBackground(UUID key, Map<String, String> form) {
        return CompletableFuture.supplyAsync(() -> register(key, form), browsers);
    }

    private ResponseEntity<JsonNode> register(UUID key, Map<String, String> form) {
        var headers = new HttpHeaders();
        headers.set("Idempotency-Key", key.toString());
        return rest.exchange("/api/account/register", HttpMethod.POST, new HttpEntity<>(form, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> activate(Email email) {
        var link = UriComponentsBuilder.fromUri(email.link()).build().getQueryParams().toSingleValueMap();
        return rest.postForEntity("/api/account/activate", link, JsonNode.class);
    }

    private static Map<String, String> form(String name, int number) {
        return Map.of("companyName", "Test Stay", "address", "14 Studio Road", "countryOfResidence", "VN",
                "email", name + "@slow-mail.example.test", "phone", "+84901002" + number,
                "password", "Example7!", "confirmPassword", "Example7!");
    }

    private record Email(SimpleMailMessage message, CompletableFuture<Void> answer) {
        void accept() {
            answer.complete(null);
        }

        void refuse() {
            answer.completeExceptionally(new MailSendException("no answer"));
        }

        URI link() {
            return URI.create(message.getText().lines().filter(line -> line.startsWith("http")).findFirst().orElseThrow());
        }

        UUID accountId() {
            return UUID.fromString(UriComponentsBuilder.fromUri(link()).build().getQueryParams().getFirst("accountId"));
        }
    }
}
