package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-50b: a commit that outlasts the 3 seconds Account Service waits for an answer. The request has failed, but the
 * database still saves the change, so the new phone number must not become free for another account.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
class SlowCommitTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired TestRestTemplate rest;
    @Autowired AccountFixtures accounts;
    @Autowired ProfileService profiles;

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
    }

    @BeforeEach
    void useHttpClientWithoutStatusRetries() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    @Test
    void aPhoneSavedByALateCommitBecomesTheSignInPhone() {
        Account account = accounts.activeAccount(1);
        UUID key = UUID.randomUUID();

        var late = withCommitsTaking(4, "account_shard_1", "provider_account", account,
                () -> edit(account, key, phone("901000401")));

        assertThat(late.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(phones(account)).containsExactly("+84901000401:CURRENT");
        assertTaken("901000401");
        // The browser's retry gets the saved result.
        assertThat(edit(account, key, phone("901000401")).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void aPhoneStaysReservedWhileTheCommitIsStillOpen() throws Exception {
        Account account = accounts.activeAccount(1);

        try (Connection open = commitsWaitFor("account_shard_1", "provider_account", account)) {
            edit(account, UUID.randomUUID(), phone("901000402"));
            assertRecoveryLeavesTheReservation(account, "901000402");
        }
        assertRecoveryFinishes(account, "901000402");
    }

    /** The placement still names the old shard, which holds the old phone, until the commit ends. */
    @Test
    void aPhoneStaysReservedWhileTheCommitOfAMoveIsStillOpen() throws Exception {
        Account account = accounts.activeAccount(1);

        try (Connection open = commitsWaitFor("account_directory", "account_placement", account)) {
            edit(account, UUID.randomUUID(), """
                    {"countryOfResidence": "US", "phoneCountryCode": "+84", "phoneNumber": "901000404"}""");
            assertRecoveryLeavesTheReservation(account, "901000404");
        }
        assertRecoveryFinishes(account, "901000404");
    }

    /** The account moves to the other shard, and saving its new place is what takes long. */
    @Test
    void aPhoneSavedWithALateMoveToAnotherShardBecomesTheSignInPhone() {
        Account account = accounts.activeAccount(1);

        var late = withCommitsTaking(10, "account_directory", "account_placement", account,
                () -> edit(account, UUID.randomUUID(), """
                        {"countryOfResidence": "US", "phoneCountryCode": "+84", "phoneNumber": "901000403"}"""));

        assertThat(late.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(accounts.shard2.queryForObject("SELECT phone FROM provider_account WHERE account_id = ?",
                String.class, account.id())).isEqualTo("+84901000403");
        assertThat(phones(account)).containsExactly("+84901000403:CURRENT");
        assertTaken("901000403");
    }

    private void assertRecoveryLeavesTheReservation(Account account, String number) {
        accounts.directory.update("UPDATE login_directory_entry SET reserved_at = now() - interval '10 minutes'"
                + " WHERE account_id = ? AND state = 'RESERVED'", account.id());
        profiles.recoverPhoneChanges();
        assertThat(phones(account)).containsExactlyInAnyOrder(account.phone() + ":CURRENT", "+84" + number + ":RESERVED");
        assertTaken(number);
    }

    /** The commit ends soon after its lock is free, but not at once. */
    private void assertRecoveryFinishes(Account account, String number) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        do {
            Thread.sleep(100);
            profiles.recoverPhoneChanges();
        } while (phones(account).size() > 1 && System.nanoTime() < deadline);
        assertThat(phones(account)).containsExactly("+84" + number + ":CURRENT");
        assertTaken(number);
    }

    private void assertTaken(String number) {
        var other = edit(accounts.activeAccount(1), UUID.randomUUID(), phone(number));
        assertThat(other.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(other.getBody().path("error").path("code").asText()).isEqualTo("PHONE_ALREADY_USED");
    }

    /** Delays every commit that updates the account's row in this table. PostgreSQL finishes it without the client. */
    private static <T> T withCommitsTaking(int seconds, String databaseName, String table, Account account,
                                           Supplier<T> request) {
        beforeCommits("pg_sleep(" + seconds + ")", databaseName, table, account);
        return request.get();
    }

    /** Holds every commit that updates the account's row in this table until the returned connection is closed. */
    private static Connection commitsWaitFor(String databaseName, String table, Account account) throws SQLException {
        long lock = account.id().getMostSignificantBits();
        beforeCommits("pg_advisory_xact_lock(" + lock + ")", databaseName, table, account);
        Connection holder = database(databaseName).getConnection();
        new JdbcTemplate(new SingleConnectionDataSource(holder, true)).execute("SELECT pg_advisory_lock(" + lock + ")");
        return holder;
    }

    private static void beforeCommits(String call, String databaseName, String table, Account account) {
        var database = new JdbcTemplate(database(databaseName));
        String name = "slow_commit_" + account.id().toString().replace("-", "");
        // Once per commit: the profile event (M2-67) updates the account's row a second time, but not its phone.
        String column = "provider_account".equals(table) ? "phone" : "shard_id";
        database.execute("CREATE FUNCTION " + name + "() RETURNS trigger LANGUAGE plpgsql AS "
                + "$$ BEGIN PERFORM " + call + "; RETURN NULL; END $$");
        database.execute("CREATE CONSTRAINT TRIGGER " + name + " AFTER UPDATE OF " + column + " ON " + table
                + " DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.account_id = '" + account.id() + "')"
                + " EXECUTE FUNCTION " + name + "()");
    }

    /** Not from the service's pools: creating a trigger may have to wait for the late commit of another test. */
    private static DataSource database(String name) {
        return new DriverManagerDataSource("jdbc:postgresql://" + POSTGRES.getHost() + ":"
                + POSTGRES.getMappedPort(5432) + "/" + name, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private ResponseEntity<JsonNode> edit(Account account, UUID key, String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(ProfileController.PROVIDER_HEADER, account.id().toString());
        headers.set("If-Match", "1");
        headers.set("Idempotency-Key", key.toString());
        return rest.exchange("/api/v1/providers/me/profile", HttpMethod.PATCH, new HttpEntity<>(body, headers),
                JsonNode.class);
    }

    private static String phone(String number) {
        return "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"" + number + "\"}";
    }

    private List<String> phones(Account account) {
        return accounts.directory.queryForList("""
                SELECT identifier_value || ':' || state FROM login_directory_entry
                 WHERE account_id = ? AND identifier_type = 'PHONE' ORDER BY identifier_value
                """, String.class, account.id());
    }
}
