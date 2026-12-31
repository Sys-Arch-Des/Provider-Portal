package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "eureka.client.enabled=false")
@Testcontainers
class AccountServiceApplicationTest {

    private static final String DIRECTORY = "account_directory";
    private static final String SHARD_1 = "account_shard_1";
    private static final String SHARD_2 = "account_shard_2";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired
    private TestRestTemplate rest;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registerTarget(registry, "directory", DIRECTORY);
        registerTarget(registry, "shard1", SHARD_1);
        registerTarget(registry, "shard2", SHARD_2);
    }

    @Test
    void healthIsUp() {
        ResponseEntity<String> response = rest.getForEntity("/actuator/health", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void mailSettingsAreCheckedAtStartup(@Autowired ApplicationContext context) {
        assertThat(context.getBeansOfType(SmtpSettingsCheck.class)).hasSize(1);
    }

    @Test
    void startupMigratesOneDirectoryAndBothShards() throws SQLException {
        assertThat(domainTables(DIRECTORY)).containsExactlyInAnyOrder(
                "country", "shard", "residence_shard_map", "registration_attempt",
                "account_placement", "login_directory_entry", "sso_identity", "account_move",
                "sso_sign_in_code");

        List<String> shardTables = List.of("provider_account", "activation_challenge", "activation_send",
                "resend_request", "app_session", "failed_login", "shard_account_guard",
                "shard_registration_outcome", "outbox_event", "inbox_message", "profile_edit", "provider_logo");
        assertThat(domainTables(SHARD_1)).containsExactlyInAnyOrderElementsOf(shardTables);
        assertThat(domainTables(SHARD_2)).containsExactlyInAnyOrderElementsOf(shardTables);

        assertThat(values(DIRECTORY, """
                SELECT map.country_code || ':' || shard.destination_ref || ':' || shard.is_default::text
                FROM residence_shard_map map
                JOIN shard USING (shard_id)
                ORDER BY map.country_code
                """)).containsExactly("US:shard-2:false", "VN:shard-1:true");
        assertThat(migrationVersions(DIRECTORY)).containsExactly("1", "2", "3", "3.1", "4", "5", "6", "7");
        assertThat(migrationVersions(SHARD_1)).containsExactly("1", "2", "3", "4", "5", "6", "7");
        assertThat(migrationVersions(SHARD_2)).containsExactly("1", "2", "3", "4", "5", "6", "7");
        for (String shard : List.of(SHARD_1, SHARD_2)) {
            assertMessagingMigrations(shard);
            assertThat(values(shard, """
                    SELECT column_name FROM information_schema.columns
                     WHERE table_name = 'outbox_event' AND column_name IN ('seq', 'next_attempt_at', 'publish_attempts')
                    """)).containsExactlyInAnyOrder("seq", "next_attempt_at", "publish_attempts");
        }
        assertThat(values(SHARD_1, "SELECT checksum::text FROM flyway_schema_history WHERE version = '1'"))
                .containsExactlyElementsOf(values(SHARD_2,
                        "SELECT checksum::text FROM flyway_schema_history WHERE version = '1'"));
    }

    @Test
    void competingClaimsTargetingDifferentShardsCanCommitOnlyOnce() throws Exception {
        UUID account1 = UUID.randomUUID();
        UUID account2 = UUID.randomUUID();
        try (var connection = connect(DIRECTORY)) {
            createPlacement(connection, account1, 1);
            createPlacement(connection, account2, 2);
        }

        String email = UUID.randomUUID() + "@example.test";
        var ready = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> reserveEmail(ready, account1, email));
            var second = executor.submit(() -> reserveEmail(ready, account2, email));
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("committed", "23505");
        }

        try (var connection = connect(DIRECTORY)) {
            execute(connection, """
                    INSERT INTO login_directory_entry
                        (identifier_type, identifier_value, account_id, state)
                    VALUES ('EMAIL', 'current@example.test', ?, 'CURRENT')
                    """, account1);
            execute(connection, """
                    INSERT INTO login_directory_entry
                        (identifier_type, identifier_value, account_id, state)
                    VALUES ('EMAIL', 'replacement@example.test', ?, 'RESERVED')
                    """, account1);
            assertSqlState("23505", () -> execute(connection, """
                    UPDATE login_directory_entry SET state = 'CURRENT'
                    WHERE identifier_value = 'replacement@example.test'
                    """));
        }
    }

    @Test
    void directoryConstrainsAttemptsSsoBindingsAndUnfinishedMoves() throws SQLException {
        try (var connection = connect(DIRECTORY)) {
            UUID account = UUID.randomUUID();
            UUID attempt = createPlacement(connection, account, 1);
            UUID otherAccount = UUID.randomUUID();
            createPlacement(connection, otherAccount, 2);
            assertSqlState("23514", () -> execute(connection, """
                    INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state)
                    VALUES ('EMAIL', 'MixedCase@example.test', ?, 'RESERVED')
                    """, otherAccount));
            assertSqlState("23505", () -> execute(connection, """
                    INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                    VALUES (?, 2, ?, 'RESERVED')
                    """, UUID.randomUUID(), attempt));

            String ssoAttempt = """
                    INSERT INTO registration_attempt
                        (attempt_id, attempt_token_hash, auth_method, status, sso_issuer, sso_subject)
                    VALUES (?, 'attempt-hash', 'SSO', 'STARTED', 'https://issuer.example.test', ?)
                    """;
            String subject = UUID.randomUUID().toString();
            execute(connection, ssoAttempt, UUID.randomUUID(), subject);
            assertSqlState("23505", () -> execute(connection, ssoAttempt, UUID.randomUUID(), subject));

            String ssoBinding = """
                    INSERT INTO sso_identity (issuer, subject, account_id)
                    VALUES ('https://issuer.example.test', ?, ?)
                    """;
            execute(connection, ssoBinding, subject, account);
            assertSqlState("23505", () -> execute(connection, ssoBinding, subject, otherAccount));

            String move = """
                    INSERT INTO account_move
                        (move_id, account_id, requested_country, source_shard_id, destination_shard_id,
                         generation, state)
                    VALUES (?, ?, 'US', 1, 2, ?, 'REQUESTED')
                    """;
            UUID firstMove = UUID.randomUUID();
            execute(connection, move, firstMove, account, 1);
            assertSqlState("23505", () -> execute(connection, move, UUID.randomUUID(), account, 2));
            execute(connection, "UPDATE account_move SET state = 'CLEANED' WHERE move_id = ?", firstMove);
            execute(connection, move, UUID.randomUUID(), account, 2);
        }
    }

    @Test
    void bothShardsEnforceAccountAndActivationConstraints() throws SQLException {
        for (String database : List.of(SHARD_1, SHARD_2)) {
            checkShardConstraints(database);
        }
    }

    @Test
    void startupRecoversWhenTheMissingThirdDatabaseIsProvisioned() throws SQLException {
        try (var admin = connect(POSTGRES.getDatabaseName())) {
            execute(admin, "CREATE DATABASE retry_directory");
            execute(admin, "CREATE DATABASE retry_shard_1");
            assertThatThrownBy(() -> {
                try (var ignored = startService("retry_directory", "retry_shard_1", "retry_shard_2")) {
                    // Startup should fail while the third database is missing.
                }
            }).hasStackTraceContaining("retry_shard_2");
            assertThat(migrationVersions("retry_directory")).containsExactly("1", "2", "3", "3.1", "4", "5", "6", "7");
            assertThat(migrationVersions("retry_shard_1")).containsExactly("1", "2", "3", "4", "5", "6", "7");

            execute(admin, "CREATE DATABASE retry_shard_2");
        }
        try (var context = startService("retry_directory", "retry_shard_1", "retry_shard_2")) {
            assertThat(context.isActive()).isTrue();
            assertThat(migrationVersions("retry_directory")).containsExactly("1", "2", "3", "3.1", "4", "5", "6", "7");
            assertThat(migrationVersions("retry_shard_1")).containsExactly("1", "2", "3", "4", "5", "6", "7");
            assertThat(migrationVersions("retry_shard_2")).containsExactly("1", "2", "3", "4", "5", "6", "7");
        }
    }

    @Test
    void upgradesAV1ShardWithoutDiscardingAccountDataOrUnreconciledEvents() throws SQLException {
        String shard = "upgrade_shard";
        try (var admin = connect(POSTGRES.getDatabaseName())) {
            execute(admin, "CREATE DATABASE " + shard);
        }
        Flyway.configure()
                .dataSource(jdbcUrl(shard), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration/shard").target("1").load().migrate();
        List<String> checksum = values(shard, "SELECT checksum::text FROM flyway_schema_history WHERE version = '1'");
        UUID account = UUID.randomUUID();
        try (var connection = connect(shard)) {
            execute(connection, """
                    INSERT INTO provider_account (account_id, company_name, address, country_of_residence,
                        email, phone, auth_method, password_hash, account_status)
                    VALUES (?, 'Existing hotel', 'Test address', 'VN', 'old@example.test', '+84123456789',
                        'LOCAL', 'existing-hash', 'PENDING_ACTIVATION')
                    """, account);
            execute(connection, """
                    INSERT INTO outbox_event (event_id, aggregate_id, topic, event_type, payload)
                    VALUES (?, ?, 'account.test', 'account.test', '{}'::jsonb)
                    """, UUID.randomUUID(), account);
        }

        assertThatThrownBy(() -> {
            try (var ignored = startService(DIRECTORY, shard, SHARD_2)) {
                // Startup should refuse a legacy outbox with unreconciled rows.
            }
        }).hasStackTraceContaining("Legacy account outbox contains rows");
        assertThat(values(shard, "SELECT count(*)::text FROM outbox_event")).containsExactly("1");
        assertThat(migrationVersions(shard)).containsExactly("1");
        try (var connection = connect(shard)) {
            execute(connection, "DELETE FROM outbox_event");
        }

        try (var context = startService(DIRECTORY, shard, SHARD_2)) {
            assertThat(context.isActive()).isTrue();
        }
        assertThat(values(shard, "SELECT checksum::text FROM flyway_schema_history WHERE version = '1'"))
                .isEqualTo(checksum);
        assertMessagingMigrations(shard);
        assertThat(values(shard, """
                SELECT email || ':' || (activated_at IS NULL)::text FROM provider_account
                """)).containsExactly("old@example.test:true");

        try (var connection = connect(shard)) {
            execute(connection, "UPDATE provider_account SET account_status = 'ACTIVE' WHERE account_id = ?", account);
        }
        assertThat(values(shard, """
                SELECT (activated_at IS NOT NULL AND updated_at >= created_at)::text FROM provider_account
                """)).containsExactly("true");
        List<String> activated = values(shard, "SELECT activated_at::text FROM provider_account");
        try (var connection = connect(shard)) {
            execute(connection, "UPDATE provider_account SET company_name = 'Renamed hotel' WHERE account_id = ?", account);
        }
        assertThat(values(shard, "SELECT activated_at::text FROM provider_account")).isEqualTo(activated);
    }

    private static void checkShardConstraints(String database) throws SQLException {
        try (var connection = connect(database)) {
            UUID account = UUID.randomUUID();
            UUID otherAccount = UUID.randomUUID();
            UUID send = UUID.randomUUID();
            String provider = """
                    INSERT INTO provider_account
                        (account_id, company_name, address, country_of_residence, email, phone,
                         auth_method, password_hash, account_status)
                    VALUES (?, 'Example hotel', 'Test address', 'VN', 'office@example.test', '+84123456789',
                            ?, ?, 'ACTIVE')
                    """;
            assertSqlState("23514", () -> execute(connection, provider, account, "LOCAL", null));
            assertSqlState("23514", () -> execute(connection, provider, account, "SSO", "unexpected-hash"));
            execute(connection, provider, account, "LOCAL", "password-hash");
            execute(connection, provider, otherAccount, "SSO", null);

            String challenge = """
                    INSERT INTO activation_challenge (account_id, version, token_hash, expires_at, state)
                    VALUES (?, ?, 'token-hash', CURRENT_TIMESTAMP + interval '1 day', 'CURRENT')
                    """;
            execute(connection, challenge, account, 1);
            assertSqlState("23505", () -> execute(connection, challenge, account, 2));

            String activationSend = """
                    INSERT INTO activation_send (send_id, account_id, version, state)
                    VALUES (?, ?, ?, 'QUEUED')
                    """;
            assertSqlState("23503", () -> execute(connection, activationSend, send, account, 2));
            execute(connection, activationSend, send, account, 1);
            execute(connection, activationSend, UUID.randomUUID(), account, 1);

            String resend = "INSERT INTO resend_request (account_id, request_id, send_id) VALUES (?, ?, ?)";
            assertSqlState("23503", () -> execute(connection, resend, otherAccount, UUID.randomUUID(), send));
            execute(connection, resend, account, UUID.randomUUID(), send);

            String failure = """
                    INSERT INTO failed_login (failure_id, account_id, failed_at)
                    VALUES (?, ?, TIMESTAMPTZ '2026-12-16 00:00:00+00')
                    """;
            execute(connection, failure, UUID.randomUUID(), account);
            execute(connection, failure, UUID.randomUUID(), account);

            UUID absentAccount = UUID.randomUUID();
            execute(connection, "INSERT INTO shard_account_guard (account_id, mode) VALUES (?, 'MOVED')",
                    absentAccount);
            execute(connection, """
                    INSERT INTO shard_registration_outcome (attempt_id, account_id, outcome)
                    VALUES (?, ?, 'CANCELLED')
                    """, UUID.randomUUID(), absentAccount);
        }
    }

    private static ConfigurableApplicationContext startService(String directory, String shard1, String shard2) {
        List<String> args = new ArrayList<>(List.of("--eureka.client.enabled=false"));
        addConnectionArgs(args, "directory", directory);
        addConnectionArgs(args, "shard1", shard1);
        addConnectionArgs(args, "shard2", shard2);
        return new SpringApplicationBuilder(AccountServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run(args.toArray(String[]::new));
    }

    private static void addConnectionArgs(List<String> args, String target, String database) {
        String prefix = "--account.database." + target + ".";
        args.add(prefix + "url=" + jdbcUrl(database));
        args.add(prefix + "username=" + POSTGRES.getUsername());
        args.add(prefix + "password=" + POSTGRES.getPassword());
    }

    private static String reserveEmail(CyclicBarrier ready, UUID account, String email) throws Exception {
        try (var connection = connect(DIRECTORY)) {
            ready.await(5, TimeUnit.SECONDS);
            execute(connection, """
                    INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state)
                    VALUES ('EMAIL', ?, ?, 'RESERVED')
                    """, email, account);
            return "committed";
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                return e.getSQLState();
            }
            throw e;
        }
    }

    private static UUID createPlacement(Connection connection, UUID account, int shard) throws SQLException {
        UUID attempt = UUID.randomUUID();
        execute(connection, """
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status)
                VALUES (?, 'attempt-hash', 'LOCAL', 'PENDING')
                """, attempt);
        execute(connection, """
                INSERT INTO account_placement (account_id, registration_attempt_id, shard_id, status)
                VALUES (?, ?, ?, 'RESERVED')
                """, account, attempt, shard);
        return attempt;
    }

    private static void execute(Connection connection, String sql, Object... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            statement.executeUpdate();
        }
    }

    private static void assertSqlState(String sqlState, ThrowingCallable sql) {
        assertThatThrownBy(sql).isInstanceOfSatisfying(SQLException.class,
                error -> assertThat(error.getSQLState()).isEqualTo(sqlState));
    }

    private static void registerTarget(DynamicPropertyRegistry registry, String name, String database) {
        String prefix = "account.database." + name + ".";
        registry.add(prefix + "url", () -> jdbcUrl(database));
        registry.add(prefix + "username", POSTGRES::getUsername);
        registry.add(prefix + "password", POSTGRES::getPassword);
    }

    private static String jdbcUrl(String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432), database);
    }

    private static Connection connect(String database) throws SQLException {
        return DriverManager.getConnection(jdbcUrl(database), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static List<String> domainTables(String database) throws SQLException {
        assertThat(values(database, "SELECT current_database()")).containsExactly(database);
        return values(database, """
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                  AND table_name NOT IN ('flyway_schema_history', 'flyway_schema_history_pp_messaging')
                """);
    }

    private static void assertMessagingMigrations(String shard) throws SQLException {
        assertThat(values(shard, """
                SELECT version FROM flyway_schema_history_pp_messaging
                WHERE success AND type = 'SQL' ORDER BY installed_rank
                """)).containsExactly("1", "2", "3");
    }

    private static List<String> migrationVersions(String database) throws SQLException {
        return values(database, """
                SELECT version FROM flyway_schema_history
                WHERE success AND version IS NOT NULL ORDER BY installed_rank
                """);
    }

    private static List<String> values(String database, String query) throws SQLException {
        try (var connection = connect(database);
                var statement = connection.createStatement();
                var rows = statement.executeQuery(query)) {
            var values = new ArrayList<String>();
            while (rows.next()) {
                values.add(rows.getString(1));
            }
            return values;
        }
    }
}
