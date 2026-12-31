package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * M2-50b: the recovery job settles a reserved phone number while the account is still changing. Each test holds a
 * lock, or sets the state between two steps, so the order of the steps does not depend on timing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
class PhoneRecoveryTest {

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

    /** The job read the old place just before the move changed it, and the old shard has deleted the account. */
    @Test
    void aPhoneStaysReservedWhenTheAccountHasLeftTheShard() {
        Account account = accounts.activeAccount(2);
        savedButNotSettled(account, "+84901000501");
        accounts.recordShard(account, 1);

        profiles.recoverPhoneChanges();
        assertThat(phones(account)).containsExactlyInAnyOrder(account.phone() + ":CURRENT", "+84901000501:RESERVED");

        accounts.recordShard(account, 2);
        profiles.recoverPhoneChanges();
        assertThat(phones(account)).containsExactly("+84901000501:CURRENT");
    }

    /** As above, but the old shard still has the account with its old phone, because the clean-up has not run. */
    @Test
    void aPhoneStaysReservedWhileAMoveHoldsTheAccount() {
        Account account = accounts.activeAccount(1);
        reservedLongAgo(account, "+84901000502", UUID.randomUUID());
        account.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", account.id());

        profiles.recoverPhoneChanges();
        assertThat(phones(account)).containsExactlyInAnyOrder(account.phone() + ":CURRENT", "+84901000502:RESERVED");

        account.shard().update("UPDATE shard_account_guard SET mode = 'SERVING' WHERE account_id = ?", account.id());
        profiles.recoverPhoneChanges();
        assertThat(phones(account)).containsExactly(account.phone() + ":CURRENT");
    }

    /** With two requests, because the job waits too short a time to look at it. Both settle a number in the same way. */
    @Test
    void anotherPhoneChangeWaitsUntilTheLastOneIsSettled() throws Exception {
        Account account = accounts.activeAccount(1);

        CompletableFuture<ResponseEntity<JsonNode>> last;
        CompletableFuture<ResponseEntity<JsonNode>> change;
        try (Connection shard = begin("account_shard_1"); Connection directory = begin("account_directory")) {
            lockAccount(shard, account);
            last = CompletableFuture.supplyAsync(() -> edit(account, "1", UUID.randomUUID(), "901000503"));
            awaitWaiting("provider_account");
            // The request has reserved its number. After it has saved it, it waits here before it changes the directory.
            on(directory).queryForList("SELECT 1 FROM login_directory_entry WHERE identifier_value = '+84901000503' FOR UPDATE");
            shard.commit();
            awaitWaiting("login_directory_entry");
            change = CompletableFuture.supplyAsync(() -> edit(account, "2", UUID.randomUUID(), "901000504"));
            finishesWithinASecond(change);
            directory.commit();
        }

        assertThat(last.get(10, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(change.get(10, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(savedPhone(account)).isEqualTo("+84901000504");
        assertThat(phones(account)).containsExactly("+84901000504:CURRENT");
    }

    @Test
    void aRetryRenewsItsReservation() throws Exception {
        Account account = accounts.activeAccount(1);
        UUID key = UUID.randomUUID();
        reservedLongAgo(account, "+84901000505", changeId(account, key));

        CompletableFuture<ResponseEntity<JsonNode>> retry;
        try (Connection blocker = begin("account_shard_1")) {
            lockAccount(blocker, account);
            retry = CompletableFuture.supplyAsync(() -> edit(account, "1", key, "901000505"));
            awaitWaiting("provider_account");
            assertThat(accounts.directory.queryForObject("SELECT reserved_at > now() - interval '1 minute'"
                    + " FROM login_directory_entry WHERE identifier_value = '+84901000505'", Boolean.class)).isTrue();
            blocker.commit();
        }

        assertThat(retry.get(10, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(phones(account)).containsExactly("+84901000505:CURRENT");
    }

    /** The job finds the old reservation while a retry is renewing it. */
    @Test
    void theJobKeepsAReservationThatARetryRenews() throws Exception {
        Account account = accounts.activeAccount(1);
        reservedLongAgo(account, "+84901000506", UUID.randomUUID());

        try (Connection retry = begin("account_directory")) {
            renew(on(retry), "+84901000506");
            profiles.recoverPhoneChanges();
            retry.commit();
        }
        profiles.recoverPhoneChanges();

        assertThat(phones(account)).containsExactlyInAnyOrder(account.phone() + ":CURRENT", "+84901000506:RESERVED");
    }

    /** The first request is refused after a retry with the same key has taken over its reservation. */
    @Test
    void aRefusedRequestKeepsAReservationThatARetryHasRenewed() throws Exception {
        Account account = accounts.activeAccount(1);

        CompletableFuture<ResponseEntity<JsonNode>> first;
        try (Connection blocker = begin("account_shard_1")) {
            lockAccount(blocker, account);
            first = CompletableFuture.supplyAsync(() -> edit(account, "7", UUID.randomUUID(), "901000507"));
            awaitWaiting("provider_account");
            renew(accounts.directory, "+84901000507");
            blocker.commit();
        }

        assertThat(first.get(10, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(phones(account)).containsExactlyInAnyOrder(account.phone() + ":CURRENT", "+84901000507:RESERVED");
    }

    @Test
    void theJobLeavesNoQueryWaitingInTheDatabase() throws Exception {
        Account account = accounts.activeAccount(1);
        reservedLongAgo(account, "+84901000508", UUID.randomUUID());

        try (Connection directory = begin("account_directory"); Connection shard = begin("account_shard_1")) {
            on(directory).queryForList("SELECT 1 FROM account_placement WHERE account_id = ? FOR UPDATE", account.id());
            profiles.recoverPhoneChanges();
            assertThat(waiting("account_placement")).isZero();
            directory.rollback();

            lockAccount(shard, account);
            profiles.recoverPhoneChanges();
            assertThat(waiting("provider_account")).isZero();
        }
        assertThat(phones(account)).containsExactlyInAnyOrder(account.phone() + ":CURRENT", "+84901000508:RESERVED");
    }

    /** The job holds the account's lock here, so it must not wait long, whether it finishes or releases the number. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theJobGivesUpSoonOnALockedPhoneNumber(boolean saved) throws Exception {
        Account account = accounts.activeAccount(1);
        String phone = saved ? "+84901000509" : "+84901000510";
        if (saved) savedButNotSettled(account, phone);
        else reservedLongAgo(account, phone, UUID.randomUUID());

        try (Connection blocker = begin("account_directory")) {
            on(blocker).queryForList("SELECT 1 FROM login_directory_entry WHERE identifier_value = ? FOR UPDATE", phone);
            long start = System.nanoTime();
            profiles.recoverPhoneChanges();
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
            assertThat(waiting("login_directory_entry")).isZero();
        }
        assertThat(phones(account)).containsExactlyInAnyOrder(account.phone() + ":CURRENT", phone + ":RESERVED");

        profiles.recoverPhoneChanges();
        assertThat(phones(account)).containsExactly((saved ? phone : account.phone()) + ":CURRENT");
    }

    @Test
    void fiftyStuckReservationsDoNotBlockTheNextOne() {
        Account stuck = accounts.activeAccount(1);
        stuck.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", stuck.id());
        for (int i = 0; i < 50; i++) reservedLongAgo(stuck, "+849020005" + (10 + i), UUID.randomUUID());
        Account other = accounts.activeAccount(1);
        savedButNotSettled(other, "+84903000500");

        profiles.recoverPhoneChanges();
        profiles.recoverPhoneChanges();
        assertThat(phones(other)).containsExactly("+84903000500:CURRENT");

        // The job starts again from the first one, which can now be released.
        stuck.shard().update("UPDATE shard_account_guard SET mode = 'SERVING' WHERE account_id = ?", stuck.id());
        profiles.recoverPhoneChanges();
        profiles.recoverPhoneChanges();
        assertThat(phones(stuck)).containsExactly(stuck.phone() + ":CURRENT");
    }

    /** As a request leaves it that stopped after the shard saved the number. */
    private void savedButNotSettled(Account account, String phone) {
        account.shard().update("UPDATE provider_account SET phone = ? WHERE account_id = ?", phone, account.id());
        reservedLongAgo(account, phone, UUID.randomUUID());
    }

    private void reservedLongAgo(Account account, String phone, UUID changeId) {
        accounts.directory.update("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state, change_id,
                                                   reserved_at)
                VALUES ('PHONE', ?, ?, 'RESERVED', ?, now() - interval '10 minutes')
                """, phone, account.id(), changeId);
    }

    private static UUID changeId(Account account, UUID key) {
        return UUID.nameUUIDFromBytes((account.id() + ":" + key).getBytes(StandardCharsets.US_ASCII));
    }

    private static void renew(JdbcTemplate directory, String phone) {
        directory.update("UPDATE login_directory_entry SET reserved_at = now() WHERE identifier_value = ?", phone);
    }

    private static void lockAccount(Connection shard, Account account) {
        on(shard).queryForList("SELECT 1 FROM provider_account WHERE account_id = ? FOR UPDATE", account.id());
    }

    private static Connection begin(String database) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:postgresql://" + POSTGRES.getHost() + ":"
                + POSTGRES.getMappedPort(5432) + "/" + database, POSTGRES.getUsername(), POSTGRES.getPassword());
        connection.setAutoCommit(false);
        return connection;
    }

    private static JdbcTemplate on(Connection connection) {
        return new JdbcTemplate(new SingleConnectionDataSource(connection, true));
    }

    private int waiting(String table) {
        return accounts.directory.queryForObject("SELECT count(*) FROM pg_stat_activity"
                + " WHERE wait_event_type = 'Lock' AND query LIKE '%' || ? || '%'", Integer.class, table);
    }

    private void awaitWaiting(String table) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (waiting(table) == 0 && System.nanoTime() < deadline) Thread.sleep(20);
        assertThat(waiting(table)).as("queries waiting for a lock on " + table).isPositive();
    }

    /** Gives a change that does not wait the time to finish. */
    private static void finishesWithinASecond(CompletableFuture<?> change) throws Exception {
        try {
            change.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // it waits, as it should
        }
    }

    private String savedPhone(Account account) {
        return account.shard().queryForObject("SELECT phone FROM provider_account WHERE account_id = ?", String.class,
                account.id());
    }

    private ResponseEntity<JsonNode> edit(Account account, String version, UUID key, String number) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(ProfileController.PROVIDER_HEADER, account.id().toString());
        headers.set("If-Match", version);
        headers.set("Idempotency-Key", key.toString());
        String body = "{\"phoneCountryCode\": \"+84\", \"phoneNumber\": \"" + number + "\"}";
        return rest.exchange("/api/v1/providers/me/profile", HttpMethod.PATCH, new HttpEntity<>(body, headers),
                JsonNode.class);
    }

    private List<String> phones(Account account) {
        return accounts.directory.queryForList("""
                SELECT identifier_value || ':' || state FROM login_directory_entry
                 WHERE account_id = ? AND identifier_type = 'PHONE' ORDER BY identifier_value
                """, String.class, account.id());
    }
}
