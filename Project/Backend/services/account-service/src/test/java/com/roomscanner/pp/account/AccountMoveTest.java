package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.JsonNode;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-28c: a country of residence on another shard moves the whole account there. Both shards are seeded; failures
 * are injected with database triggers, so the move fails exactly where a real outage would.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AccountMoveTest {
    private static final String PROFILE = "/api/v1/providers/me/profile";
    private static final String PASSWORD = "Example7!";
    private static final String PASSWORD_HASH = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8().encode(PASSWORD);

    private static final String TO_US = "{\"countryOfResidence\": \"US\"}";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private static LettuceConnectionFactory patientConnection;
    private static StringRedisTemplate routes;

    @Autowired TestRestTemplate rest;
    @Autowired CredentialLookup credentials;
    @Autowired AccountMover mover;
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
        registry.add("account.routing.redis.host", REDIS::getHost);
        registry.add("account.routing.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @BeforeAll
    static void connectPatiently() {
        patientConnection = AccountFixtures.patientRedis(REDIS, "");
        routes = new StringRedisTemplate(patientConnection);
    }

    @AfterAll
    static void disconnect() {
        patientConnection.destroy();
    }

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @Test
    void movesTheWholeAccountWhenTheShardChanges() {
        Seeded account = seed("+84901000601");
        assertThat(patch(account.id(), "1", UUID.randomUUID(), "{\"city\": \"Hue\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        Map<String, List<String>> before = rows(shard1, account.id());
        UUID key = UUID.randomUUID();
        String body = "{\"countryOfResidence\": \"US\", \"companyName\": \"Harbour Lodge\"}";

        var moved = patch(account.id(), "2", key, body);

        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(moved.getBody().path("countryOfResidence").asText()).isEqualTo("US");
        assertThat(moved.getBody().path("companyName").asText()).isEqualTo("Harbour Lodge");
        assertThat(moved.getBody().path("version").asLong()).isEqualTo(3);
        assertThat(placement(account.id())).isEqualTo(2);
        assertThat(guard(shard2, account.id())).isEqualTo("SERVING:1");
        assertThat(guard(shard1, account.id())).isEqualTo("MOVED:1");
        assertThat(rows(shard1, account.id()).values()).allMatch(List::isEmpty);
        assertThat(moveStates(account.id())).containsExactly("CLEANED");

        // Every record moved unchanged, apart from the edit itself and its stored response.
        Map<String, List<String>> after = rows(shard2, account.id());
        for (String table : AccountMover.ACCOUNT_TABLES) {
            if (table.equals("provider_account") || table.equals("profile_edit")) continue;
            assertThat(after.get(table)).as(table).isEqualTo(before.get(table)).isNotEmpty();
        }
        assertThat(after.get("profile_edit")).hasSize(2).containsAll(before.get("profile_edit"));
        assertThat(column(shard2, account.id(), "password_hash")).isEqualTo(PASSWORD_HASH);
        assertThat(column(shard2, account.id(), "blocked_until")).isEqualTo(account.blockedUntil());
        assertThat(column(shard2, account.id(), "created_at")).isEqualTo(account.createdAt());

        // Sign-in by email and by phone, the profile and a repeat all follow the new placement.
        var route = new CredentialLookup.Authenticated(new LoginRouteResolver.Route(account.id(), "shard-2"),
                "RECEPTIONIST");
        assertThat(credentials.verify(account.email(), PASSWORD)).isEqualTo(route);
        assertThat(credentials.verify(account.phone(), PASSWORD)).isEqualTo(route);
        assertThat(get(account.id()).path("countryOfResidence").asText()).isEqualTo("US");
        assertThat(patch(account.id(), "2", key, body).getBody()).isEqualTo(moved.getBody());
        assertThat(patch(account.id(), "3", UUID.randomUUID(), "{\"city\": \"Austin\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void copiesEveryShardTableThatHoldsAccountRows() {
        // A new table with an account_id must be added to the move, or its rows would stay behind.
        List<String> tables = new JdbcTemplate(shard1).queryForList("""
                SELECT table_name FROM information_schema.columns
                 WHERE table_schema = 'public' AND column_name = 'account_id'
                   AND table_name NOT IN ('shard_account_guard')
                """, String.class);
        assertThat(AccountMover.ACCOUNT_TABLES).containsExactlyInAnyOrderElementsOf(tables);
    }

    @Test
    void movesBackAgainOverTheGuardItLeftBehind() {
        Seeded account = seed("+84901000602");
        assertThat(patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);

        var back = patch(account.id(), "2", UUID.randomUUID(), "{\"countryOfResidence\": \"VN\"}");

        assertThat(back.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(placement(account.id())).isEqualTo(1);
        assertThat(guard(shard1, account.id())).isEqualTo("SERVING:2");
        assertThat(guard(shard2, account.id())).isEqualTo("MOVED:2");
        assertThat(moveStates(account.id())).containsExactly("CLEANED", "CLEANED");
        assertThat(get(account.id()).path("countryOfResidence").asText()).isEqualTo("VN");
    }

    @Test
    void movesWithANewPhoneAndSwitchesItsSignIn() {
        Seeded account = seed("+84901000603");

        var moved = patch(account.id(), "1", UUID.randomUUID(),
                "{\"countryOfResidence\": \"US\", \"phoneCountryCode\": \"+1\", \"phoneNumber\": \"2025550603\"}");

        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(column(shard2, account.id(), "phone")).isEqualTo("+12025550603");
        assertThat(phones(account.id())).containsExactly("+12025550603:CURRENT");
        assertThat(credentials.verify("+12025550603", PASSWORD))
                .isEqualTo(new CredentialLookup.Authenticated(new LoginRouteResolver.Route(account.id(), "shard-2"),
                        "RECEPTIONIST"));
    }

    @Test
    void aFailedCopyKeepsTheOriginalAccountAndFreesTheNewPhone() {
        Seeded account = seed("+84901000604");
        Map<String, List<String>> before = rows(shard1, account.id());

        ResponseEntity<JsonNode> failed;
        try (var ignored = failOn(shard2, "BEFORE INSERT", "provider_account", account.id())) {
            failed = patch(account.id(), "1", UUID.randomUUID(),
                    "{\"countryOfResidence\": \"US\", \"phoneCountryCode\": \"+1\", \"phoneNumber\": \"2025550604\"}");
        }

        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertOriginalIsServed(account, before);
        assertThat(guard(shard2, account.id())).isNull();
        assertThat(phones(account.id())).containsExactly(account.phone() + ":CURRENT");
        assertThat(moveStates(account.id())).containsExactly("ROLLED_BACK");

        // Once the destination works again, the same edit moves the account.
        assertThat(patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(placement(account.id())).isEqualTo(2);
    }

    @Test
    void aFailedSwitchDeletesTheCopyAndKeepsTheOriginalAccount() {
        Seeded account = seed("+84901000605");
        Map<String, List<String>> before = rows(shard1, account.id());

        ResponseEntity<JsonNode> failed;
        try (var ignored = failOn(directory, "BEFORE UPDATE", "account_placement", account.id())) {
            failed = patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}");
        }

        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertOriginalIsServed(account, before);
        // The staged copy is gone, and its guard says the account does not live there.
        assertThat(rows(shard2, account.id()).values()).allMatch(List::isEmpty);
        assertThat(guard(shard2, account.id())).isEqualTo("RETIRED:1");
        assertThat(moveStates(account.id())).containsExactly("ROLLED_BACK");
    }

    @Test
    void recoveryRollsBackAMoveThatStoppedBeforeTheSwitch(CapturedOutput log) {
        Seeded account = seed("+84901000606");
        Map<String, List<String>> before = rows(shard1, account.id());

        try (var noSwitch = failOn(directory, "BEFORE UPDATE", "account_placement", account.id());
             var noUndo = failOn(shard2, "BEFORE DELETE", "provider_account", account.id())) {
            assertThat(patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}")
                    .getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }
        assertThat(log.getOut()).containsPattern("Account move \\S+ is left for the recovery job to roll back: \\w+Exception\\R");
        // The request could not undo its copy: the account is fenced, readable, and refuses edits for now.
        assertThat(moveStates(account.id())).containsExactly("ROLLING_BACK");
        assertThat(guard(shard1, account.id())).isEqualTo("FENCED:1");
        assertThat(get(account.id()).path("countryOfResidence").asText()).isEqualTo("VN");
        var meanwhile = patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}");
        assertThat(meanwhile.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
        assertThat(code(meanwhile)).isEqualTo("ACCOUNT_MIGRATING");

        mover.recoverMoves();
        assertThat(moveStates(account.id())).containsExactly("ROLLING_BACK");
        backdateMoves(account.id());
        mover.recoverMoves();

        assertOriginalIsServed(account, before);
        assertThat(rows(shard2, account.id()).values()).allMatch(List::isEmpty);
        assertThat(moveStates(account.id())).containsExactly("ROLLED_BACK");
    }

    @Test
    void recoveryFinishesAMoveThatStoppedAfterTheSwitch(CapturedOutput log) {
        Seeded account = seed("+84901000607");

        ResponseEntity<JsonNode> moved;
        try (var ignored = failOn(shard1, "BEFORE DELETE", "provider_account", account.id())) {
            moved = patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}");
        }

        assertThat(log.getOut()).containsPattern("Account move \\S+ is switched; the recovery job finishes the clean-up: \\w+Exception\\R");
        // The switch is saved, so the edit succeeded; only the clean-up of the old copy is left.
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(placement(account.id())).isEqualTo(2);
        assertThat(guard(shard2, account.id())).isEqualTo("SERVING:1");
        assertThat(guard(shard1, account.id())).isEqualTo("FENCED:1");
        assertThat(moveStates(account.id())).containsExactly("SWITCHED");
        assertThat(get(account.id()).path("countryOfResidence").asText()).isEqualTo("US");

        backdateMoves(account.id());
        mover.recoverMoves();

        assertThat(moveStates(account.id())).containsExactly("CLEANED");
        assertThat(guard(shard1, account.id())).isEqualTo("MOVED:1");
        assertThat(rows(shard1, account.id()).values()).allMatch(List::isEmpty);
    }

    @Test
    void aMoveDeletesTheSavedEmailRoute() {
        Seeded account = seed("+84901000651");
        // Saved directly, because a sign-in skips Redis for five seconds after the test that freezes it.
        routes.opsForValue().set(routeKey(account), account.id() + "|shard-1");

        assertThat(patch(account.id(), "1", UUID.randomUUID(), TO_US).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(routes.hasKey(routeKey(account))).isFalse();
        assertThat(credentials.verify(account.email(), PASSWORD)).isEqualTo(signedIn(account, "shard-2"));
    }

    @Test
    void aMoveFinishedByRecoveryDeletesTheSavedEmailRoute() throws Exception {
        Seeded account = seed("+84901000652");
        try (var failure = failOn(shard2, "BEFORE UPDATE", "shard_account_guard", account.id())) {
            assertThat(patch(account.id(), "1", UUID.randomUUID(), TO_US).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(moveStates(account.id())).containsExactly("SWITCHED");
        // A sign-in that read the directory just before the switch can save the old route after it.
        routes.opsForValue().set(routeKey(account), account.id() + "|shard-1");
        backdateMoves(account.id());

        mover.recoverMoves();

        assertThat(moveStates(account.id())).containsExactly("CLEANED");
        assertThat(routes.hasKey(routeKey(account))).isFalse();
        assertThat(credentials.verify(account.email(), PASSWORD)).isEqualTo(signedIn(account, "shard-2"));
    }

    @Test
    void aFrozenRedisDoesNotFailAMove() {
        Seeded account = seed("+84901000653");
        assertThat(credentials.verify(account.email(), PASSWORD)).isEqualTo(signedIn(account, "shard-1"));

        var docker = DockerClientFactory.lazyClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            assertThat(patch(account.id(), "1", UUID.randomUUID(), TO_US).getStatusCode()).isEqualTo(HttpStatus.OK);
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
        assertThat(moveStates(account.id())).containsExactly("CLEANED");
        assertThat(credentials.verify(account.email(), PASSWORD)).isEqualTo(signedIn(account, "shard-2"));
    }

    @Test
    void theProfileIsReadFromTheNewShardBeforeItsGuardServes() {
        Seeded account = seed("+84901000609");

        ResponseEntity<JsonNode> moved;
        try (var ignored = failOn(shard2, "BEFORE UPDATE", "shard_account_guard", account.id())) {
            moved = patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}");
        }

        // The switch is saved, but the new shard's guard could not be set to SERVING.
        assertThat(moved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(placement(account.id())).isEqualTo(2);
        assertThat(guard(shard2, account.id())).isEqualTo("STAGED:1");
        assertThat(moveStates(account.id())).containsExactly("SWITCHED");
        var profile = getEntity(account.id());
        assertThat(profile.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(profile.getBody().path("countryOfResidence").asText()).isEqualTo("US");

        backdateMoves(account.id());
        mover.recoverMoves();

        assertThat(moveStates(account.id())).containsExactly("CLEANED");
        assertThat(guard(shard2, account.id())).isEqualTo("SERVING:1");
        assertThat(guard(shard1, account.id())).isEqualTo("MOVED:1");
    }

    @Test
    void theCleanUpWaitsForAnEditThatLockedTheAccountFirst() throws Exception {
        Seeded account = seed("+84901000610");
        try (var ignored = failOn(shard1, "BEFORE DELETE", "provider_account", account.id())) {
            assertThat(patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}")
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(moveStates(account.id())).containsExactly("SWITCHED");
        backdateMoves(account.id());

        // An edit, or a logo upload, on the old shard locks the account row and then its guard.
        try (Connection edit = shard1.getConnection()) {
            edit.setAutoCommit(false);
            try (var lock = edit.prepareStatement("SELECT 1 FROM provider_account WHERE account_id = ? FOR UPDATE")) {
                lock.setObject(1, account.id());
                lock.executeQuery().close();
            }
            CompletableFuture<Void> cleanUp = CompletableFuture.runAsync(mover::recoverMoves);
            awaitLockWait(shard1);
            try (var timeout = edit.createStatement();
                 var lock = edit.prepareStatement("SELECT mode FROM shard_account_guard WHERE account_id = ? FOR UPDATE")) {
                timeout.execute("SET LOCAL lock_timeout = '5s'");
                lock.setObject(1, account.id());
                lock.executeQuery().close();
            }
            edit.commit();
            cleanUp.get(30, TimeUnit.SECONDS);
        }

        assertThat(moveStates(account.id())).containsExactly("CLEANED");
        assertThat(guard(shard1, account.id())).isEqualTo("MOVED:1");
        assertThat(rows(shard1, account.id()).values()).allMatch(List::isEmpty);
    }

    /** The edit read the old shard just before the switch, so it finds only the guard that the move left there. */
    @Test
    void anEditForAnAccountThatHasJustMovedCanBeRepeated() {
        Seeded account = seed("+84901000611");
        assertThat(patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        UUID key = UUID.randomUUID();

        recordShard(account.id(), 1);
        var refused = patch(account.id(), "2", key, "{\"city\": \"Austin\"}");
        recordShard(account.id(), 2);

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
        assertThat(code(refused)).isEqualTo("ACCOUNT_MIGRATING");
        assertThat(refused.getBody().at("/error/retryable").asBoolean()).isTrue();
        assertThat(patch(account.id(), "2", key, "{\"city\": \"Austin\"}").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private void recordShard(UUID id, int shardId) {
        new JdbcTemplate(directory).update("UPDATE account_placement SET shard_id = ? WHERE account_id = ?", shardId, id);
    }

    @Test
    void anUnfinishedMoveRefusesAnotherOne() {
        Seeded account = seed("+84901000608");
        new JdbcTemplate(directory).update("""
                INSERT INTO account_move (move_id, account_id, requested_country, source_shard_id,
                                          destination_shard_id, generation, state)
                VALUES (?, ?, 'US', 1, 2, 1, 'REQUESTED')
                """, UUID.randomUUID(), account.id());

        var refused = patch(account.id(), "1", UUID.randomUUID(), "{\"countryOfResidence\": \"US\"}");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
        assertThat(code(refused)).isEqualTo("ACCOUNT_MIGRATING");
        assertThat(placement(account.id())).isEqualTo(1);
        assertThat(guard(shard1, account.id())).isEqualTo("SERVING:0");
    }

    private static String routeKey(Seeded account) {
        return "pp:route:email:" + account.email();
    }

    private static CredentialLookup.Authenticated signedIn(Seeded account, String destination) {
        return new CredentialLookup.Authenticated(new LoginRouteResolver.Route(account.id(), destination),
                "RECEPTIONIST");
    }

    private void assertOriginalIsServed(Seeded account, Map<String, List<String>> before) {
        assertThat(placement(account.id())).isEqualTo(1);
        assertThat(guard(shard1, account.id())).isEqualTo("SERVING:1");
        assertThat(rows(shard1, account.id())).isEqualTo(before);
        assertThat(credentials.verify(account.email(), PASSWORD))
                .isEqualTo(new CredentialLookup.Authenticated(new LoginRouteResolver.Route(account.id(), "shard-1"),
                        "RECEPTIONIST"));
        JsonNode profile = get(account.id());
        assertThat(profile.path("countryOfResidence").asText()).isEqualTo("VN");
        assertThat(profile.path("version").asLong()).isEqualTo(1);
    }

    /** A database trigger that fails one statement for this account until the returned handle is closed. */
    private InjectedFailure failOn(DataSource database, String timing, String table, UUID accountId) {
        String name = "fail_" + table + "_" + accountId.toString().replace("-", "");
        var jdbc = new JdbcTemplate(database);
        jdbc.execute("CREATE FUNCTION " + name + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                + "IF coalesce(NEW.account_id, OLD.account_id) = '" + accountId + "' THEN "
                + "RAISE EXCEPTION 'injected failure'; END IF; RETURN coalesce(NEW, OLD); END $$");
        jdbc.execute("CREATE TRIGGER " + name + " " + timing + " ON " + table + " FOR EACH ROW EXECUTE FUNCTION "
                + name + "()");
        return () -> {
            jdbc.execute("DROP TRIGGER " + name + " ON " + table);
            jdbc.execute("DROP FUNCTION " + name + "()");
        };
    }

    private Map<String, List<String>> rows(DataSource shard, UUID id) {
        var jdbc = new JdbcTemplate(shard);
        var rows = new LinkedHashMap<String, List<String>>();
        for (String table : AccountMover.ACCOUNT_TABLES) {
            rows.put(table, jdbc.queryForList("SELECT row_to_json(t)::text FROM " + table
                    + " t WHERE account_id = ? ORDER BY row_to_json(t)::text", String.class, id));
        }
        return rows;
    }

    private String guard(DataSource shard, UUID id) {
        return new JdbcTemplate(shard).query("SELECT mode || ':' || generation FROM shard_account_guard WHERE account_id = ?",
                (rs, row) -> rs.getString(1), id).stream().findFirst().orElse(null);
    }

    private String column(DataSource shard, UUID id, String column) {
        return new JdbcTemplate(shard).queryForObject("SELECT " + column + "::text FROM provider_account WHERE account_id = ?",
                String.class, id);
    }

    private int placement(UUID id) {
        return new JdbcTemplate(directory).queryForObject("SELECT shard_id FROM account_placement WHERE account_id = ?",
                Integer.class, id);
    }

    private List<String> moveStates(UUID id) {
        return new JdbcTemplate(directory).queryForList(
                "SELECT state FROM account_move WHERE account_id = ? ORDER BY generation", String.class, id);
    }

    private void backdateMoves(UUID id) {
        new JdbcTemplate(directory).update(
                "UPDATE account_move SET updated_at = now() - interval '2 minutes' WHERE account_id = ?", id);
    }

    private List<String> phones(UUID id) {
        return new JdbcTemplate(directory).queryForList("""
                SELECT identifier_value || ':' || state FROM login_directory_entry
                 WHERE account_id = ? AND identifier_type = 'PHONE' ORDER BY identifier_value
                """, String.class, id);
    }

    private ResponseEntity<JsonNode> patch(UUID id, String version, UUID key, String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(ProfileController.PROVIDER_HEADER, id.toString());
        headers.set("If-Match", version);
        headers.set("Idempotency-Key", key.toString());
        return rest.exchange(PROFILE, HttpMethod.PATCH, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode get(UUID id) {
        return getEntity(id).getBody();
    }

    private ResponseEntity<JsonNode> getEntity(UUID id) {
        var headers = new HttpHeaders();
        headers.set(ProfileController.PROVIDER_HEADER, id.toString());
        return rest.exchange(PROFILE, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    /** Waits until a session on this database waits for a row lock. */
    private static void awaitLockWait(DataSource database) throws InterruptedException {
        var jdbc = new JdbcTemplate(database);
        for (int i = 0; i < 200; i++) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT count(*)::int FROM pg_stat_activity
                     WHERE datname = current_database() AND wait_event_type = 'Lock'
                    """, Integer.class);
            if (waiting != null && waiting > 0) return;
            Thread.sleep(50);
        }
        throw new AssertionError("Nothing waited for a lock");
    }

    private static String code(ResponseEntity<JsonNode> response) {
        return response.getBody().path("error").path("code").asText();
    }

    /**
     * An active VN account on shard 1 with a record in every account table: a used activation link and its send,
     * a resend, an open session, a recent failed sign-in, the registration outcome and a block end.
     */
    private Seeded seed(String phone) {
        UUID id = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        UUID send = UUID.randomUUID();
        String email = id + "@example.test";
        var dir = new JdbcTemplate(directory);
        dir.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status)
                VALUES (?, 'seed', 'LOCAL', 'COMPLETE')
                """, attempt);
        dir.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, 1, ?, 'PLACED')
                """, id, attempt);
        dir.update("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state)
                VALUES ('EMAIL', ?, ?, 'CURRENT'), ('PHONE', ?, ?, 'CURRENT')
                """, email, id, phone, id);
        var shard = new JdbcTemplate(shard1);
        shard.update("""
                INSERT INTO provider_account (account_id, company_name, address, country_of_residence, email, phone,
                                              auth_method, password_hash, account_status, blocked_until, created_at)
                VALUES (?, 'Sunrise Homestay', '12 Le Loi, District 1', 'VN', ?, ?, 'LOCAL', ?, 'ACTIVE',
                        now() - interval '1 day', now() - interval '30 days')
                """, id, email, phone, PASSWORD_HASH);
        shard.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, 'SERVING')", id);
        shard.update("""
                INSERT INTO provider_logo (logo_id, account_id, content, width, height)
                VALUES (?, ?, decode('52494646', 'hex'), 256, 128)
                """, UUID.randomUUID(), id);
        shard.update("""
                INSERT INTO activation_challenge (account_id, version, expires_at, state)
                VALUES (?, 1, now() - interval '29 days', 'USED')
                """, id);
        shard.update("INSERT INTO activation_send (send_id, account_id, version, state) VALUES (?, ?, 1, 'ACCEPTED')",
                send, id);
        shard.update("INSERT INTO resend_request (account_id, request_id, send_id) VALUES (?, ?, ?)",
                id, UUID.randomUUID(), send);
        shard.update("""
                INSERT INTO app_session (session_id, account_id, auth_method, issued_at, refresh_secret_hash,
                                         refresh_expires_at, latest_access_expires_at)
                VALUES (?, ?, 'LOCAL', now(), 'refresh-hash', now() + interval '7 days', now() + interval '15 minutes')
                """, UUID.randomUUID(), id);
        shard.update("INSERT INTO failed_login (failure_id, account_id, failed_at) VALUES (?, ?, now())",
                UUID.randomUUID(), id);
        shard.update("INSERT INTO shard_registration_outcome (attempt_id, account_id, outcome) VALUES (?, ?, 'CREATED')",
                attempt, id);
        return new Seeded(id, email, phone, column(shard1, id, "blocked_until"), column(shard1, id, "created_at"));
    }

    /** Removes the trigger again. */
    private interface InjectedFailure extends AutoCloseable {
        @Override
        void close();
    }

    private record Seeded(UUID id, String email, String phone, String blockedUntil, String createdAt) {}
}
