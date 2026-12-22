package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.roomscanner.pp.account.AccountFixtures.Account;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
class PasswordLockoutTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    private static final Instant START = Instant.parse("2026-12-22T03:00:00Z");

    @Autowired AccountFixtures accounts;
    @Autowired CredentialLookup credentials;
    @Autowired AccountShardTransactions shards;

    private final MutableClock clock = new MutableClock(START);
    private PasswordLockout lockout;

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
    }

    @BeforeEach
    void useTheFakeClock() {
        lockout = new PasswordLockout(shards, clock);
    }

    @Test
    void fiveFailuresAcrossEmailAndPhoneBlockBothForFiveMinutes() {
        Account account = accounts.activeAccount(2);
        for (int attempt = 1; attempt <= 4; attempt++) {
            fail(attempt % 2 == 0 ? account.phone() : account.email());
        }
        assertThat(allowed(account.email())).isTrue();

        fail(account.phone());
        assertThat(allowed(account.email())).isFalse();
        assertThat(allowed(account.phone())).isFalse();

        clock.advance(Duration.ofMinutes(5).minusMillis(1));
        assertThat(allowed(account.email())).isFalse();
        clock.advance(Duration.ofMillis(1));
        assertThat(allowed(account.email())).isTrue();
        assertThat(allowed(account.phone())).isTrue();
    }

    @Test
    void failuresOlderThanSixtySecondsDoNotCount() {
        Account account = accounts.activeAccount(1);
        fail(account.email());
        clock.advance(Duration.ofSeconds(60).plusMillis(1));
        for (int attempt = 1; attempt <= 4; attempt++) fail(account.email());
        assertThat(allowed(account.email())).isTrue();

        fail(account.email());
        assertThat(allowed(account.email())).isFalse();
    }

    @Test
    void fifthFailureExactlySixtySecondsAfterTheFirstBlocks() {
        Account account = accounts.activeAccount(1);
        for (int attempt = 1; attempt <= 4; attempt++) fail(account.email());
        clock.advance(Duration.ofSeconds(60));
        fail(account.email());
        assertThat(allowed(account.email())).isFalse();
    }

    @Test
    void failuresDuringTheBlockLeaveItsEndUnchangedAndDoNotCarryOver() {
        Account account = accounts.activeAccount(1);
        for (int attempt = 1; attempt <= 5; attempt++) fail(account.email());
        clock.advance(Duration.ofMinutes(5).minusSeconds(1));
        for (int attempt = 1; attempt <= 5; attempt++) fail(account.phone());
        assertThat(blockedUntil(account)).isEqualTo(START.plus(Duration.ofMinutes(5)));

        clock.advance(Duration.ofSeconds(1));
        assertThat(allowed(account.email())).isTrue();
        fail(account.email());
        assertThat(allowed(account.email())).isTrue();
    }

    @RepeatedTest(5)
    void concurrentFailuresTriggerExactlyOneLockout() throws Exception {
        Account account = accounts.activeAccount(2);
        int attempts = 8;
        var ready = new CyclicBarrier(attempts);
        try (var executor = Executors.newFixedThreadPool(attempts)) {
            var results = new ArrayList<Future<?>>();
            for (int attempt = 0; attempt < attempts; attempt++) {
                // Check the password first. Hashing time would otherwise spread the attempts out and hide a race.
                var wrong = (CredentialLookup.IncorrectPassword) credentials.verify(
                        attempt % 2 == 0 ? account.email() : account.phone(), "Wrong7!");
                results.add(executor.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    lockout.recordFailure(wrong.route());
                    return null;
                }));
            }
            for (Future<?> result : results) result.get(30, TimeUnit.SECONDS);
        }

        assertThat(recordedFailures(account)).isEqualTo(5);
        assertThat(blockedUntil(account)).isEqualTo(START.plus(Duration.ofMinutes(5)));
    }

    @Test
    void lockoutOnOneAccountLeavesAnotherAccountAvailable() {
        Account blocked = accounts.activeAccount(1);
        Account other = accounts.activeAccount(1);
        for (int attempt = 1; attempt <= 5; attempt++) fail(blocked.email());
        assertThat(allowed(blocked.email())).isFalse();
        assertThat(allowed(other.email())).isTrue();
    }

    @Test
    void fencedAccountNeitherRecordsAFailureNorStartsASession() {
        Account account = accounts.activeAccount(1);
        var wrong = (CredentialLookup.IncorrectPassword) credentials.verify(account.email(), "Wrong7!");
        account.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", account.id());

        lockout.recordFailure(wrong.route());
        assertThat(recordedFailures(account)).isZero();
        assertThat(lockout.unlessBlocked(wrong.route(), shard -> true)).isEmpty();
    }

    private void fail(String identifier) {
        lockout.recordFailure(((CredentialLookup.IncorrectPassword) credentials.verify(identifier, "Wrong7!")).route());
    }

    private boolean allowed(String identifier) {
        var correct = (CredentialLookup.Authenticated) credentials.verify(identifier, AccountFixtures.PASSWORD);
        return lockout.unlessBlocked(correct.route(), shard -> true).orElse(false);
    }

    private static Instant blockedUntil(Account account) {
        return account.shard().queryForObject("SELECT blocked_until FROM provider_account WHERE account_id = ?",
                Timestamp.class, account.id()).toInstant();
    }

    private static long recordedFailures(Account account) {
        return account.shard().queryForObject("SELECT count(*) FROM failed_login WHERE account_id = ?",
                Long.class, account.id());
    }
}
