package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.UUID;

import javax.sql.DataSource;

import com.roomscanner.pp.account.AccountFixtures.Account;
import com.roomscanner.pp.account.LoginRouteResolver.Route;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Email sign-in through a disposable Redis, with every database traced to show which ones a sign-in reads. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
class RedisEmailRoutingTest {
    private static final String REDIS_PASSWORD = "routing-test";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", REDIS_PASSWORD);

    @Autowired CredentialLookup credentials;
    @Autowired AccountFixtures accounts;
    @Autowired PasswordEncoder passwords;
    @Autowired @Qualifier("routingRedis") StringRedisTemplate redis;
    @Autowired @Qualifier("directoryDataSource") DataSource directorySource;
    @Autowired @Qualifier("shard1DataSource") DataSource shard1Source;
    @Autowired @Qualifier("shard2DataSource") DataSource shard2Source;

    private DataSource directory;
    private DataSource shard1;
    private DataSource shard2;
    private CredentialLookup traced;

    @DynamicPropertySource
    static void stores(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        registry.add("account.routing.redis.host", REDIS::getHost);
        registry.add("account.routing.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("account.routing.redis.password", () -> REDIS_PASSWORD);
    }

    @BeforeEach
    void traceDatabases() {
        directory = mock(DataSource.class, delegatesTo(directorySource));
        shard1 = mock(DataSource.class, delegatesTo(shard1Source));
        shard2 = mock(DataSource.class, delegatesTo(shard2Source));
        traced = lookup(redis);
    }

    @Test
    void firstEmailSignInSavesTheRouteAndTheNextOneReadsOnlyRedisAndTheChosenShard() throws Exception {
        Account account = accounts.activeAccount(2);
        assertThat(traced.verify(account.email(), AccountFixtures.PASSWORD)).isEqualTo(authenticated(account, "shard-2"));
        verify(directory).getConnection();
        assertThat(redis.opsForValue().get(key(account.email()))).isEqualTo(account.id() + "|shard-2");
        assertThat(redis.getExpire(key(account.email()))).isBetween(1L, 300L);

        clearInvocations(directory, shard2);
        assertThat(traced.verify(" " + account.email().toUpperCase() + " ", AccountFixtures.PASSWORD))
                .isEqualTo(authenticated(account, "shard-2"));
        verify(shard2).getConnection();
        verifyNoInteractions(directory, shard1);
    }

    @Test
    void theRunningServiceRoutesEmailThroughRedis() {
        Account account = accounts.activeAccount(1);
        assertThat(credentials.verify(account.email(), AccountFixtures.PASSWORD))
                .isEqualTo(authenticated(account, "shard-1"));
        assertThat(redis.hasKey(key(account.email()))).isTrue();
    }

    @Test
    void aMappingNeverAuthenticatesWithoutTheCorrectPassword() {
        Account account = accounts.activeAccount(1);
        save(account.email(), account.id() + "|shard-1");

        assertThat(traced.verify(account.email(), "Wrong7!"))
                .isEqualTo(new CredentialLookup.IncorrectPassword(new Route(account.id(), "shard-1")));
        verifyNoInteractions(directory, shard2);
    }

    @Test
    void aMappingToAnotherAccountIsRejectedByTheShardEvenWithThatAccountsPassword() throws Exception {
        Account victim = accounts.activeAccount(1);
        String stranger = UUID.randomUUID() + "@example.test";
        save(stranger, victim.id() + "|shard-1");

        assertThat(traced.verify(stranger, AccountFixtures.PASSWORD)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
        verify(shard1).getConnection();
        verifyNoInteractions(shard2);
    }

    @Test
    void aStaleMappingIsRejectedWithoutProbingTheOtherShardAndRecoversWhenItExpires() throws Exception {
        Account account = accounts.activeAccount(2);
        save(account.email(), account.id() + "|shard-1");

        assertThat(traced.verify(account.email(), AccountFixtures.PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
        verify(shard1).getConnection();
        verifyNoInteractions(shard2);

        redis.delete(key(account.email())); // what the expiry does
        assertThat(traced.verify(account.email(), AccountFixtures.PASSWORD))
                .isEqualTo(authenticated(account, "shard-2"));
    }

    @Test
    void phoneSignInStaysOnTheDirectory() throws Exception {
        Account account = accounts.activeAccount(1);
        assertThat(traced.verify(account.phone(), AccountFixtures.PASSWORD)).isEqualTo(authenticated(account, "shard-1"));
        verify(directory).getConnection();
        assertThat(redis.keys("*" + account.phone() + "*")).isEmpty();
    }

    @Test
    void anUnknownEmailIsNotSavedSoALaterRegistrationWorksAtOnce() {
        String email = UUID.randomUUID() + "@example.test";
        assertThat(traced.verify(email, AccountFixtures.PASSWORD)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(redis.hasKey(key(email))).isFalse();
        verifyNoInteractions(shard1, shard2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "broken", "not-a-uuid|shard-1", "|shard-1", "7f0b1c9e-3c55-4a34-9d0c-6f5a1f1b2c3d|",
            "7f0b1c9e-3c55-4a34-9d0c-6f5a1f1b2c3d|shard-9"})
    void anUnusableMappingFallsBackToTheDirectoryAndIsReplaced(String value) {
        Account account = accounts.activeAccount(1);
        save(account.email(), value);

        assertThat(traced.verify(account.email(), AccountFixtures.PASSWORD)).isEqualTo(authenticated(account, "shard-1"));
        assertThat(redis.opsForValue().get(key(account.email()))).isEqualTo(account.id() + "|shard-1");
    }

    @Test
    void signInUsesTheDirectoryWhenRedisRefusesConnections() throws Exception {
        int closedPort;
        try (var socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        assertSignInWorksWithRedisAt(closedPort);
    }

    @Test
    void signInUsesTheDirectorySoonWhenRedisDoesNotAnswer() throws Exception {
        try (var silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            assertSignInWorksWithRedisAt(silent.getLocalPort());
        }
    }

    private void assertSignInWorksWithRedisAt(int port) {
        Account account = accounts.activeAccount(2);
        var connection = new EmailRoutingConfiguration().routingRedisConnection("127.0.0.1", port, "");
        connection.afterPropertiesSet();
        connection.start();
        try {
            CredentialLookup withoutRedis = lookup(new StringRedisTemplate(connection));
            long started = System.nanoTime();
            assertThat(withoutRedis.verify(account.email(), AccountFixtures.PASSWORD))
                    .isEqualTo(authenticated(account, "shard-2"));
            // Far above the 500 ms timeout for slow CI, and far below the 60 s that the client waits by default.
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
            verifyNoInteractions(shard1);
        } finally {
            connection.destroy();
        }
    }

    private CredentialLookup lookup(StringRedisTemplate store) {
        var shards = new AccountShardDataSources(shard1, shard2);
        var routes = new RedisLoginRouteResolver(new DirectoryLoginRouteResolver(directory), store, shards);
        return new CredentialLookup(routes, shards, passwords);
    }

    private void save(String email, String value) {
        redis.opsForValue().set(key(email), value, Duration.ofMinutes(1));
    }

    private static String key(String email) {
        return "pp:route:email:" + email;
    }

    private static CredentialLookup.Authenticated authenticated(Account account, String destination) {
        return new CredentialLookup.Authenticated(new Route(account.id(), destination), "RECEPTIONIST");
    }
}
