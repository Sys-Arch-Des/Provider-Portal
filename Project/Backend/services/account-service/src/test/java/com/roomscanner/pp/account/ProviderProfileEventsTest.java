package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.roomscanner.pp.account.AccountFixtures.Account;
import com.roomscanner.pp.messaging.outbox.OutboxRelayScheduler;

import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

/**
 * M2-67 on real PostgreSQL and Kafka: the events that tell Search a provider's name, category and logo. The scheduled
 * relay and the scheduled job wait for an hour in tests (test application.yml), so every event read from the outbox was
 * written by the step the test names.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false", "account.public-base-url=https://portal.example.test/",
        "account.registration.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="})
@Import(AccountFixtures.class)
@Testcontainers
class ProviderProfileEventsTest {
    private static final String PROFILE = "/api/v1/providers/me/profile";
    private static final String TO_US = "{\"countryOfResidence\": \"US\"}";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;
    @Autowired RegistrationService registrations;
    @Autowired ProviderProfileEvents events;
    @Autowired AccountMover mover;
    @Autowired OutboxRelayScheduler relays;
    @Autowired ObjectMapper json;
    @MockitoBean JavaMailSender mail;

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @BeforeEach
    void startWithoutAccountsToPublish() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
        events.publishMissing();
        for (JdbcTemplate shard : List.of(accounts.shard1, accounts.shard2)) shard.update("DELETE FROM outbox_event");
    }

    @Test
    void anAccountIsPublishedWhenItIsActivatedAndNotBefore() {
        var headers = new HttpHeaders();
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        var registered = rest.exchange("/api/account/register", HttpMethod.POST, new HttpEntity<>(Map.of(
                "companyName", "Lotus Hotel", "address", "1 Le Loi", "countryOfResidence", "VN",
                "email", "lotus@example.test", "phone", "+84901670001", "password", "Example7!",
                "confirmPassword", "Example7!"), headers), JsonNode.class);
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        UUID id = UUID.fromString(registered.getBody().path("accountId").asText());
        events.publishMissing();
        assertThat(published(accounts.shard1, id)).isEmpty();

        var sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(sent.capture());
        Map<String, String> link = UriComponentsBuilder
                .fromUriString(sent.getValue().getText().lines().skip(1).findFirst().orElseThrow()).build()
                .getQueryParams().toSingleValueMap();
        for (String status : List.of("ACTIVE", "ALREADY_ACTIVE")) { // the second click changes nothing
            assertThat(rest.postForEntity("/api/account/activate", link, JsonNode.class).getBody().path("status").asText())
                    .isEqualTo(status);
        }

        assertThat(published(accounts.shard1, id)).containsExactly(profile(id, "Lotus Hotel", null, null, 1));
    }

    @Test
    void anAccountCreatedWithGoogleIsPublishedAtOnce() {
        UUID id = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        var details = new GoogleRegistrationForm.Details("Mai House", "2 Le Loi", "US", "+12025550167");

        for (int i = 0; i < 2; i++) { // a repeat after a lost answer creates nothing
            registrations.shard("shard-2").createExternal(attempt, id, "mai@example.test", details);
        }

        assertThat(published(accounts.shard2, id)).containsExactly(profile(id, "Mai House", null, null, 1));
    }

    @Test
    void anEditIsPublishedOnceWithTheNewNameAndCategory() {
        Account account = accounts.activeAccount(1);
        UUID key = UUID.randomUUID();
        String body = "{\"companyName\": \"Đà Nẵng Riverside\", \"category\": \"HOTEL\"}";

        assertThat(patch(account, 1, key, body).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(patch(account, 1, key, body).getStatusCode()).isEqualTo(HttpStatus.OK); // the same request again
        assertThat(patch(account, 1, UUID.randomUUID(), "{\"category\": \"RESORT\"}").getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT); // refused: another version is stored
        assertThat(patch(account, 2, UUID.randomUUID(), "{\"category\": \"RESORT\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);

        assertThat(published(account)).containsExactly(
                profile(account.id(), "Đà Nẵng Riverside", "HOTEL", null, 1),
                profile(account.id(), "Đà Nẵng Riverside", "RESORT", null, 2));
    }

    @Test
    void thePublicNameIsPublishedWhenTheProviderHasOne() {
        Account account = accounts.activeAccount(1);
        account.shard().update("UPDATE provider_account SET display_name = 'Lodge by the Sea' WHERE account_id = ?",
                account.id());

        patch(account, 1, UUID.randomUUID(), "{\"category\": \"HOMESTAY\"}");

        assertThat(published(account)).containsExactly(profile(account.id(), "Lodge by the Sea", "HOMESTAY", null, 1));
    }

    @Test
    void aNewLogoIsPublishedWithTheAddressCustomersCanLoadItFrom() throws Exception {
        Account account = accounts.activeAccount(1);

        var uploaded = upload(account);

        assertThat(uploaded.getStatusCode()).isEqualTo(HttpStatus.OK);
        String path = uploaded.getBody().path("url").asText();
        assertThat(path).startsWith("/api/v1/providers/");
        assertThat(published(account)).containsExactly(
                profile(account.id(), "Fixture Lodge", null, "https://portal.example.test" + path, 1));
    }

    /** The event and the change are saved together or not at all. */
    @Test
    void aChangeWhoseEventCannotBeSavedIsNotSavedEither() throws Exception {
        Account account = accounts.activeAccount(1);
        account.shard().execute("ALTER TABLE outbox_event ADD CONSTRAINT refuse_for_test CHECK (false) NOT VALID");
        try {
            assertThat(patch(account, 1, UUID.randomUUID(), "{\"companyName\": \"Not saved\"}").getStatusCode())
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(upload(account).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        } finally {
            account.shard().execute("ALTER TABLE outbox_event DROP CONSTRAINT refuse_for_test");
        }

        assertThat(account.shard().queryForMap("SELECT company_name, version, logo, event_version FROM provider_account "
                + "WHERE account_id = ?", account.id())).containsEntry("company_name", "Fixture Lodge")
                .containsEntry("version", 1L).containsEntry("logo", null).containsEntry("event_version", 0L);
    }

    /** Search ignores a version it already has, so the version must keep rising across the shards. */
    @Test
    void aCountryMovePublishesTheSavedDetailsFromTheNewShardWithAHigherVersion() {
        Account account = accounts.activeAccount(1);
        patch(account, 1, UUID.randomUUID(), "{\"category\": \"HOTEL\"}");
        relays.runOnce();

        assertThat(patch(account, 2, UUID.randomUUID(),
                "{\"countryOfResidence\": \"US\", \"companyName\": \"Harbour Lodge\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        relays.runOnce();
        assertThat(patch(account, 3, UUID.randomUUID(), "{\"countryOfResidence\": \"VN\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);

        assertThat(published(accounts.shard2, account.id()))
                .containsExactly(profile(account.id(), "Harbour Lodge", "HOTEL", null, 2));
        assertThat(published(accounts.shard1, account.id())).containsExactly(
                profile(account.id(), "Fixture Lodge", "HOTEL", null, 1),
                profile(account.id(), "Harbour Lodge", "HOTEL", null, 3));
    }

    /**
     * Each shard sends its own events, so one that still waits on the old shard could reach Kafka after the new
     * shard's. A compacted topic keeps the last message of a provider, and a new Search group would read the old name.
     */
    @Test
    void anEventThatStillWaitsOnTheOldShardIsDroppedByTheMove() {
        Account account = accounts.activeAccount(1);
        Account other = accounts.activeAccount(1);
        patch(account, 1, UUID.randomUUID(), "{\"companyName\": \"Old name\"}");
        patch(other, 1, UUID.randomUUID(), "{\"companyName\": \"Other\"}");

        patch(account, 2, UUID.randomUUID(), "{\"countryOfResidence\": \"US\", \"companyName\": \"New name\"}");

        assertThat(published(accounts.shard1, account.id())).isEmpty();
        assertThat(published(accounts.shard2, account.id()))
                .containsExactly(profile(account.id(), "New name", null, null, 2));
        assertThat(published(other)).hasSize(1);
    }

    /**
     * If the old shard fails after the switch, its waiting event can still be sent. The new shard serves the account at
     * once but publishes only after the old shard's clean-up, so the newest profile is still the last one on Kafka.
     */
    @Test
    void theNewShardPublishesOnlyAfterTheOldShardDroppedItsWaitingEvent() {
        Account account = accounts.activeAccount(1);
        patch(account, 1, UUID.randomUUID(), "{\"companyName\": \"Old name\"}");
        accounts.shard1.execute("ALTER TABLE shard_account_guard ADD CONSTRAINT refuse_for_test CHECK (mode <> 'MOVED') "
                + "NOT VALID");
        try {
            assertThat(patch(account, 2, UUID.randomUUID(),
                    "{\"countryOfResidence\": \"US\", \"companyName\": \"New name\"}").getStatusCode())
                    .isEqualTo(HttpStatus.OK);
        } finally {
            accounts.shard1.execute("ALTER TABLE shard_account_guard DROP CONSTRAINT refuse_for_test");
        }
        assertThat(accounts.shard2.queryForObject("SELECT mode FROM shard_account_guard WHERE account_id = ?",
                String.class, account.id())).isEqualTo("SERVING");
        assertThat(published(accounts.shard1, account.id())).hasSize(1);
        assertThat(published(accounts.shard2, account.id())).isEmpty();

        recover(account);

        assertThat(published(accounts.shard1, account.id())).isEmpty();
        assertThat(published(accounts.shard2, account.id()))
                .containsExactly(profile(account.id(), "New name", null, null, 2));
    }

    /**
     * The new shard saves the edit before the switch. If the move is then undone, the provider keeps the old name, so
     * Search must not have been told the new one, and the next edit must still count as newer.
     */
    @Test
    void aMoveThatIsUndonePublishesNothing() {
        Account account = accounts.activeAccount(1);
        accounts.directory.execute("ALTER TABLE account_placement ADD CONSTRAINT refuse_for_test CHECK (shard_id <> 2 "
                + "OR account_id <> '" + account.id() + "') NOT VALID");
        try {
            assertThat(patch(account, 1, UUID.randomUUID(),
                    "{\"countryOfResidence\": \"US\", \"companyName\": \"Not saved\"}").getStatusCode())
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        } finally {
            accounts.directory.execute("ALTER TABLE account_placement DROP CONSTRAINT refuse_for_test");
        }
        assertThat(published(accounts.shard2, account.id())).isEmpty();
        assertThat(published(accounts.shard1, account.id())).isEmpty();

        patch(account, 1, UUID.randomUUID(), "{\"category\": \"HOTEL\"}");
        assertThat(published(account)).containsExactly(profile(account.id(), "Fixture Lodge", "HOTEL", null, 1));
    }

    @Test
    void aMoveThatStoppedAfterTheSwitchIsPublishedByItsRecovery() {
        Account account = accounts.activeAccount(1);
        accounts.shard2.execute("ALTER TABLE outbox_event ADD CONSTRAINT refuse_for_test CHECK (false) NOT VALID");
        try {
            assertThat(patch(account, 1, UUID.randomUUID(), TO_US).getStatusCode()).isEqualTo(HttpStatus.OK);
        } finally {
            accounts.shard2.execute("ALTER TABLE outbox_event DROP CONSTRAINT refuse_for_test");
        }
        assertThat(published(accounts.shard2, account.id())).isEmpty();

        recover(account);
        recover(account);

        assertThat(published(accounts.shard2, account.id()))
                .containsExactly(profile(account.id(), "Fixture Lodge", null, null, 1));
    }

    /**
     * A slow request can reach the last step after the recovery job finished its move, even while the next move has
     * already read the account. An event from here would then use up the version of that move's own event.
     */
    @Test
    void aMoveThatIsFinishedAgainPublishesNothingMore() {
        Account account = accounts.activeAccount(1);
        patch(account, 1, UUID.randomUUID(), TO_US);
        AccountMover.Move move = moveToUs(account);

        mover.finish(move);
        // The same, but the job finishes the move and the next one starts just after this request read SWITCHED.
        accounts.directory.update("UPDATE account_move SET state = 'SWITCHED' WHERE move_id = ?", move.moveId());
        accounts.shard2.update("UPDATE shard_account_guard SET mode = 'FENCED', move_id = ? WHERE account_id = ?",
                UUID.randomUUID(), account.id());
        mover.finish(move);

        assertThat(published(accounts.shard2, account.id()))
                .containsExactly(profile(account.id(), "Fixture Lodge", null, null, 1));
    }

    /**
     * The next move locks the account and reads its event version. If the last step did not wait for that lock, it would
     * still see its own move in the guard and use up the version of the next move's event, which Search then ignores.
     */
    @Test
    void theLastStepWaitsForAMoveThatHasJustStarted() throws Exception {
        Account account = accounts.activeAccount(1);
        accounts.shard1.execute("ALTER TABLE shard_account_guard ADD CONSTRAINT refuse_for_test CHECK (mode <> 'MOVED') "
                + "NOT VALID");
        try {
            patch(account, 1, UUID.randomUUID(), TO_US);
        } finally {
            accounts.shard1.execute("ALTER TABLE shard_account_guard DROP CONSTRAINT refuse_for_test");
        }
        AccountMover.Move move = moveToUs(account);

        CompletableFuture<Void> finish;
        try (Connection oldShard = lockAccount(accounts.shard1, account)) {
            finish = CompletableFuture.runAsync(() -> mover.finish(move));
            awaitLockWait(accounts.shard1); // the new shard serves the account; the clean-up of the old one waits
            try (Connection nextMove = lockAccount(accounts.shard2, account)) {
                nextMove.createStatement().execute("UPDATE shard_account_guard SET mode = 'FENCED', move_id = '"
                        + UUID.randomUUID() + "' WHERE account_id = '" + account.id() + "'");
                oldShard.commit();
                awaitLockWait(accounts.shard2);
                nextMove.commit();
            }
        }
        finish.get(30, TimeUnit.SECONDS);

        assertThat(published(accounts.shard2, account.id())).isEmpty();
    }

    @Test
    void accountsFromBeforeThisChangeArePublishedOnceFromBothShards() {
        Account vietnam = accounts.activeAccount(1);
        Account unitedStates = accounts.activeAccount(2);
        vietnam.shard().update("UPDATE provider_account SET category = 'HOTEL', logo = '{\"url\": \"/api/v1/x.webp\"}' "
                + "WHERE account_id = ?", vietnam.id());

        events.publishMissing();
        events.publishMissing();

        assertThat(published(vietnam)).containsExactly(
                profile(vietnam.id(), "Fixture Lodge", "HOTEL", "https://portal.example.test/api/v1/x.webp", 1));
        assertThat(published(unitedStates)).containsExactly(
                profile(unitedStates.id(), "Fixture Lodge", null, null, 1));
    }

    @Test
    void moreOldAccountsThanOneBatchArePublishedInOneRun() {
        oldAccounts(ProviderProfileEvents.BATCH_SIZE * 2 + 5);

        events.publishMissing();

        assertThat(accounts.shard1.queryForObject("SELECT count(DISTINCT aggregate_id) FROM outbox_event", Integer.class))
                .isEqualTo(ProviderProfileEvents.BATCH_SIZE * 2 + 5);
    }

    /** Two copies of the service run the job at the same moment. */
    @Test
    void twoCopiesOfTheJobPublishEveryAccountOnce() {
        int count = ProviderProfileEvents.BATCH_SIZE * 3;
        oldAccounts(count);

        CompletableFuture.allOf(CompletableFuture.runAsync(events::publishMissing),
                CompletableFuture.runAsync(events::publishMissing)).join();

        assertThat(accounts.shard1.queryForMap("SELECT count(*) AS events, count(DISTINCT aggregate_id) AS accounts "
                + "FROM outbox_event")).containsEntry("events", (long) count).containsEntry("accounts", (long) count);
    }

    /** While an account is being moved or changed, that step publishes it. The job leaves it alone and does not wait. */
    @Test
    void theJobSkipsAnAccountThatIsBeingMovedOrChanged() throws Exception {
        Account moving = accounts.activeAccount(1);
        Account changing = accounts.activeAccount(1);
        Account free = accounts.activeAccount(1);
        moving.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", moving.id());

        try (Connection edit = accounts.shard1.getDataSource().getConnection()) {
            edit.setAutoCommit(false);
            edit.createStatement().execute("SELECT 1 FROM provider_account WHERE account_id = '" + changing.id()
                    + "' FOR UPDATE");
            events.publishMissing();
            edit.rollback();
            edit.setAutoCommit(true);
        }

        assertThat(published(moving)).isEmpty();
        assertThat(published(changing)).isEmpty();
        assertThat(published(free)).hasSize(1);
        moving.shard().update("UPDATE shard_account_guard SET mode = 'SERVING' WHERE account_id = ?", moving.id());
    }

    @Test
    void aShardThatFailsDoesNotStopTheOther() {
        Account vietnam = accounts.activeAccount(1);
        Account unitedStates = accounts.activeAccount(2);
        for (JdbcTemplate broken : List.of(accounts.shard1, accounts.shard2)) {
            broken.execute("ALTER TABLE outbox_event ADD CONSTRAINT refuse_for_test CHECK (false) NOT VALID");
            try {
                events.publishMissing();
            } finally {
                broken.execute("ALTER TABLE outbox_event DROP CONSTRAINT refuse_for_test");
            }
            Account other = broken == accounts.shard1 ? unitedStates : vietnam;
            assertThat(published(other)).hasSize(1);
        }
    }

    /** The whole message as Search receives it. Nothing private is in it (PP-SEARCH-S02). */
    @Test
    void theMessageOnKafkaHasTheProviderAsItsKeyAndOnlyPublicDetails() throws Exception {
        Account account = accounts.activeAccount(1);
        patch(account, 1, UUID.randomUUID(), "{\"category\": \"HOTEL\", \"city\": \"Hue\", \"addressLine\": \"9 Private Road\"}");

        relays.runOnce();

        JsonNode message = json.readTree(received(account.id().toString()));
        assertThat(message.path("type").asText()).isEqualTo("provider.profile.updated");
        assertThat(message.path("messageId").asText()).isNotBlank();
        assertThat(message.path("correlationId").asText()).isNotBlank();
        assertThat(read(message.path("payload").toString())).isEqualTo(profile(account.id(), "Fixture Lodge", "HOTEL", null, 1));
        assertThat(message.toString()).doesNotContain(account.email(), account.phone(), "9 Private Road", "password");
        assertThat(account.shard().queryForObject("SELECT count(*) FROM outbox_event WHERE published_at IS NULL",
                Integer.class)).isZero();
    }

    /** The only move of an account that started on shard 1. */
    private AccountMover.Move moveToUs(Account account) {
        return accounts.directory.queryForObject("SELECT move_id, generation FROM account_move WHERE account_id = ?",
                (rs, row) -> new AccountMover.Move(rs.getObject("move_id", UUID.class), account.id(),
                        rs.getLong("generation"), "shard-1", "shard-2"), account.id());
    }

    /** A transaction that holds the account's row until it commits. */
    private static Connection lockAccount(JdbcTemplate shard, Account account) throws SQLException {
        Connection connection = shard.getDataSource().getConnection();
        connection.setAutoCommit(false);
        connection.createStatement().execute("SELECT 1 FROM provider_account WHERE account_id = '" + account.id()
                + "' FOR UPDATE");
        return connection;
    }

    /** Waits until a session on this shard waits for a row lock. */
    private static void awaitLockWait(JdbcTemplate shard) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (shard.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                    + "AND wait_event_type = 'Lock'", Integer.class) > 0) return;
            Thread.sleep(50);
        }
        throw new AssertionError("Nothing waited for a lock");
    }

    /** The recovery job takes a move whose last step is more than a minute old. */
    private void recover(Account account) {
        accounts.directory.update("UPDATE account_move SET updated_at = now() - interval '2 minutes' WHERE account_id = ?",
                account.id());
        mover.recoverMoves();
    }

    /** Active accounts on shard 1 that were never published. */
    private void oldAccounts(int count) {
        accounts.shard1.update("""
                WITH old AS (
                    INSERT INTO provider_account (account_id, company_name, address, country_of_residence, email, phone,
                                                  auth_method, account_status)
                    SELECT gen_random_uuid(), 'Old ' || n, 'a', 'VN', gen_random_uuid() || '@old.test', '+84900000000',
                           'SSO', 'ACTIVE'
                      FROM generate_series(1, ?) n
                    RETURNING account_id)
                INSERT INTO shard_account_guard (account_id, mode) SELECT account_id, 'SERVING' FROM old
                """, count);
    }

    private static String received(String key) {
        var config = new Properties();
        config.put("bootstrap.servers", KAFKA.getBootstrapServers());
        config.put("group.id", UUID.randomUUID().toString());
        config.put("auto.offset.reset", "earliest");
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of("pp.profile.events"));
            for (int i = 0; i < 30; i++) {
                for (var message : consumer.poll(Duration.ofSeconds(1))) {
                    if (key.equals(message.key())) return message.value();
                }
            }
        }
        throw new AssertionError("No message with key " + key);
    }

    private JsonNode profile(UUID provider, String name, String category, String logoUrl, long version) {
        return json.createObjectNode().put("providerId", provider.toString()).put("name", name)
                .put("category", category).put("logoUrl", logoUrl).put("version", version);
    }

    private List<JsonNode> published(Account account) {
        return published(account.shard(), account.id());
    }

    private List<JsonNode> published(JdbcTemplate shard, UUID provider) {
        return shard.query("SELECT payload->>'payload' FROM outbox_event WHERE aggregate_id = ? AND topic = "
                + "'pp.profile.events' ORDER BY seq", (rs, row) -> read(rs.getString(1)), provider.toString());
    }

    /** Numbers compare by value: 1 is an int when it is read and a long when the test writes it. */
    private JsonNode read(String payload) {
        try {
            var node = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(payload);
            return node.put("version", node.path("version").asLong());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AssertionError(e);
        }
    }

    private ResponseEntity<JsonNode> patch(Account account, long version, UUID key, String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(ProfileController.PROVIDER_HEADER, account.id().toString());
        headers.set("If-Match", Long.toString(version));
        headers.set("Idempotency-Key", key.toString());
        return rest.exchange(PROFILE, HttpMethod.PATCH, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> upload(Account account) throws Exception {
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB), "png", png);
        var form = new LinkedMultiValueMap<String, Object>();
        form.add("file", new ByteArrayResource(png.toByteArray()) {
            @Override
            public String getFilename() {
                return "logo.png";
            }
        });
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.set(ProfileController.PROVIDER_HEADER, account.id().toString());
        return rest.exchange("/api/v1/providers/me/logo", HttpMethod.PUT, new HttpEntity<>(form, headers), JsonNode.class);
    }
}
