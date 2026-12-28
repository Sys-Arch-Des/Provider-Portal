package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.github.dockerjava.api.DockerClient;
import com.roomscanner.pp.account.AccountFixtures.Account;
import com.roomscanner.pp.account.LoginRouteResolver.Route;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Email sign-in through a disposable Redis, with every database traced to show which ones a sign-in reads. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "eureka.client.enabled=false")
@Import(AccountFixtures.class)
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RedisEmailRoutingTest {
    private static final String REDIS_PASSWORD = "routing-test";
    private static final DockerClient DOCKER = DockerClientFactory.lazyClient();

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", REDIS_PASSWORD);

    @Autowired CredentialLookup credentials;
    @Autowired AccountFixtures accounts;
    @Autowired PasswordEncoder passwords;
    @Autowired @Qualifier("routingRedis") StringRedisTemplate serviceRedis; // Gives up after 500 ms.
    @Autowired @Qualifier("directoryDataSource") DataSource directorySource;
    @Autowired @Qualifier("shard1DataSource") DataSource shard1Source;
    @Autowired @Qualifier("shard2DataSource") DataSource shard2Source;

    private static LettuceConnectionFactory patientConnection;
    private static StringRedisTemplate redis;

    private DataSource directory;
    private DataSource shard1;
    private DataSource shard2;
    private CredentialLookup traced;
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-27T00:00:00Z"));

    @DynamicPropertySource
    static void stores(DynamicPropertyRegistry registry) {
        AccountFixtures.registerDatabases(registry, POSTGRES);
        registry.add("account.routing.redis.host", REDIS::getHost);
        registry.add("account.routing.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("account.routing.redis.password", () -> REDIS_PASSWORD);
    }

    @BeforeAll
    static void connectPatiently() {
        patientConnection = AccountFixtures.patientRedis(REDIS, REDIS_PASSWORD);
        redis = new StringRedisTemplate(patientConnection);
    }

    @AfterAll
    static void disconnect() {
        patientConnection.destroy();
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
    void anOldRouteIsCorrectedFromTheDirectoryWithinTheSameSignIn() throws Exception {
        Account account = accounts.activeAccount(2);
        save(account.email(), account.id() + "|shard-1");
        PasswordEncoder compared = mock(PasswordEncoder.class, delegatesTo(passwords));
        CredentialLookup signIn = lookup(redis, compared);
        clearInvocations(compared);

        assertThat(signIn.verify(account.email(), AccountFixtures.PASSWORD)).isEqualTo(authenticated(account, "shard-2"));
        verify(shard1).getConnection();
        verify(directory).getConnection();
        verify(shard2).getConnection();
        verify(compared).matches(eq(AccountFixtures.PASSWORD), anyString());
        assertThat(redis.opsForValue().get(key(account.email()))).isEqualTo(account.id() + "|shard-2");
        assertThat(redis.getExpire(key(account.email()))).isBetween(61L, 300L);
    }

    @Test
    void aWrongPasswordOnAnOldRouteIsCountedOnTheCurrentShard() {
        Account account = accounts.activeAccount(2);
        save(account.email(), account.id() + "|shard-1");

        assertThat(traced.verify(account.email(), "Wrong7!"))
                .isEqualTo(new CredentialLookup.IncorrectPassword(new Route(account.id(), "shard-2")));
    }

    @Test
    void aRejectionByTheCurrentShardDoesNotReachTheOtherShard() throws Exception {
        Account account = accounts.activeAccount(1);
        account.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", account.id());
        save(account.email(), account.id() + "|shard-1");

        assertThat(traced.verify(account.email(), AccountFixtures.PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
        verify(shard1).getConnection();
        verify(directory).getConnection();
        verifyNoInteractions(shard2);
    }

    @Test
    void aRejectedPhoneSignInReadsTheDirectoryOnce() throws Exception {
        Account account = accounts.activeAccount(1);
        account.shard().update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", account.id());

        assertThat(traced.verify(account.phone(), AccountFixtures.PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
        verify(directory).getConnection();
    }

    @Test
    void anOldRouteIsCorrectedWithoutAskingRedisAgainAfterItFailed() throws Exception {
        Account account = accounts.activeAccount(2);
        var email = new LoginRouteResolver.Identifier(LoginRouteResolver.IdentifierType.EMAIL, account.email());
        int closedPort;
        try (var socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        var connection = connect("127.0.0.1", closedPort, "");
        try {
            StringRedisTemplate watched = spy(new StringRedisTemplate(connection));
            var routes = new RedisLoginRouteResolver(new DirectoryLoginRouteResolver(directorySource), watched,
                    new AccountShardDataSources(shard1Source, shard2Source), clock);
            routes.resolve(email);
            assertThat(routes.resolveAfterRejection(email, new Route(account.id(), "shard-1")))
                    .contains(new Route(account.id(), "shard-2"));
            verify(watched).opsForValue();
        } finally {
            connection.destroy();
        }
    }

    @Test
    void signInsUseAWorkingRedisAtTheSameTime() throws Exception {
        Account account = accounts.activeAccount(1);
        save(account.email(), account.id() + "|shard-1");
        StringRedisTemplate watched = spy(redis);
        CredentialLookup signIn = lookup(watched);
        signIn.verify(account.email(), AccountFixtures.PASSWORD);

        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            reading.countDown();
            assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        }).doCallRealMethod().when(watched).opsForValue();
        try (var threads = Executors.newSingleThreadExecutor()) {
            var held = threads.submit(() -> signIn.verify(account.email(), AccountFixtures.PASSWORD));
            try {
                assertThat(reading.await(30, TimeUnit.SECONDS)).isTrue();
                assertThat(signIn.verify(account.email(), AccountFixtures.PASSWORD))
                        .isEqualTo(authenticated(account, "shard-1"));
            } finally {
                release.countDown();
            }
            assertThat(held.get()).isEqualTo(authenticated(account, "shard-1"));
        }
        verifyNoInteractions(directory);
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
        assertSignInWorksWithRedis("127.0.0.1", closedPort, "");
    }

    @Test
    void signInUsesTheDirectoryWhenRedisRefusesThePassword() {
        assertSignInWorksWithRedis(REDIS.getHost(), REDIS.getMappedPort(6379), "not-the-password");
    }

    @Test
    void signInUsesTheDirectoryWhenRedisRefusesToSaveTheRoute() throws Exception {
        Account account = accounts.activeAccount(1);
        redisCli("CONFIG", "SET", "maxmemory", "1"); // Reads still work. A write gets an out-of-memory error.
        try {
            assertThat(traced.verify(account.email(), AccountFixtures.PASSWORD))
                    .isEqualTo(authenticated(account, "shard-1"));
        } finally {
            redisCli("CONFIG", "SET", "maxmemory", "0");
        }
        assertThat(redis.hasKey(key(account.email()))).isFalse();
    }

    @Test
    void aFrozenRedisIsWaitedForOnceAndSkippedUntilItIsTriedAgain(CapturedOutput log) {
        Account account = accounts.activeAccount(2);
        serviceRedis.hasKey("connect-first");
        StringRedisTemplate watched = spy(serviceRedis);
        CredentialLookup signIn = lookup(watched);
        signIn.verify(accounts.activeAccount(1).email(), AccountFixtures.PASSWORD); // Redis worked before it froze.
        clearInvocations(watched);

        DOCKER.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            for (int i = 0; i < 3; i++) {
                assertThat(signIn.verify(account.email(), AccountFixtures.PASSWORD))
                        .isEqualTo(authenticated(account, "shard-2"));
            }
        } finally {
            DOCKER.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
        verify(watched).opsForValue(); // One read, and no attempt to save the route.
        assertThat(log).contains("Email routing cache is unavailable").doesNotContain(account.email());

        clock.advance(RedisLoginRouteResolver.RETRY_AFTER);
        assertThat(signIn.verify(account.email(), AccountFixtures.PASSWORD))
                .isEqualTo(authenticated(account, "shard-2"));
        assertThat(redis.hasKey(key(account.email()))).isTrue();
    }

    @Test
    void aRedisThatStopsAfterConnectingIsNotWaitedFor() {
        Account account = accounts.activeAccount(2);
        var email = new LoginRouteResolver.Identifier(LoginRouteResolver.IdentifierType.EMAIL, account.email());
        try (var stopping = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)) {
            stopping.start();
            var connection = connect(stopping.getHost(), stopping.getMappedPort(6379), "");
            try {
                var routes = new RedisLoginRouteResolver(new DirectoryLoginRouteResolver(directorySource),
                        new StringRedisTemplate(connection), new AccountShardDataSources(shard1Source, shard2Source), clock);
                assertThat(routes.resolve(email)).contains(new Route(account.id(), "shard-2"));
                stopping.stop();

                long started = System.nanoTime();
                for (int i = 0; i < 20; i++) {
                    clock.advance(RedisLoginRouteResolver.RETRY_AFTER); // Every call tries Redis again.
                    assertThat(routes.resolve(email)).contains(new Route(account.id(), "shard-2"));
                }
                // Waiting out the 500 ms timeout each time would take 10 s.
                assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
            } finally {
                connection.destroy();
            }
        }
    }

    @Test
    void signInUsesTheDirectorySoonWhenRedisDoesNotAnswer() throws Exception {
        try (var silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            assertSignInWorksWithRedis("127.0.0.1", silent.getLocalPort(), "");
        }
    }

    @Test
    void signInsAtTheSameTimeDoNotQueueForARedisThatDoesNotAnswer() throws Exception {
        Account account = accounts.activeAccount(2);
        var email = new LoginRouteResolver.Identifier(LoginRouteResolver.IdentifierType.EMAIL, account.email());
        try (var silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
             var threads = Executors.newFixedThreadPool(20)) {
            var connection = connect("127.0.0.1", silent.getLocalPort(), "");
            try {
                var routes = new RedisLoginRouteResolver(new DirectoryLoginRouteResolver(directorySource),
                        new StringRedisTemplate(connection), new AccountShardDataSources(shard1Source, shard2Source), clock);
                long started = System.nanoTime();
                Callable<Optional<Route>> signIn = () -> routes.resolve(email);
                var found = threads.invokeAll(Collections.nCopies(20, signIn));
                for (var route : found) assertThat(route.get()).contains(new Route(account.id(), "shard-2"));
                // One after another, 20 waits of 500 ms would take 10 s.
                assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
            } finally {
                connection.destroy();
            }
        }
    }

    @Test
    void signInUsesTheDirectorySoonWhenTheRedisHostSwallowsConnections() throws Exception {
        // A stopped container or a dropped network refuses nothing. A full backlog behaves the same way.
        var waiting = new ArrayList<SocketChannel>();
        try (var full = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            for (int i = 0; i < 5; i++) {
                SocketChannel channel = SocketChannel.open();
                waiting.add(channel);
                channel.configureBlocking(false);
                channel.connect(full.getLocalSocketAddress());
            }
            assertSignInWorksWithRedis("127.0.0.1", full.getLocalPort(), "");
        } finally {
            for (SocketChannel channel : waiting) channel.close();
        }
    }

    private void assertSignInWorksWithRedis(String host, int port, String password) {
        Account account = accounts.activeAccount(2);
        LettuceConnectionFactory connection = connect(host, port, password);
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

    private static LettuceConnectionFactory connect(String host, int port, String password) {
        var connection = new EmailRoutingConfiguration().routingRedisConnection(host, port, password);
        connection.afterPropertiesSet();
        connection.start();
        return connection;
    }

    private CredentialLookup lookup(StringRedisTemplate store) {
        return lookup(store, passwords);
    }

    private CredentialLookup lookup(StringRedisTemplate store, PasswordEncoder encoder) {
        var shards = new AccountShardDataSources(shard1, shard2);
        var routes = new RedisLoginRouteResolver(new DirectoryLoginRouteResolver(directory), store, shards, clock);
        return new CredentialLookup(routes, shards, encoder);
    }

    private static void redisCli(String... command) throws Exception {
        var arguments = new ArrayList<>(List.of("redis-cli", "--no-auth-warning", "-a", REDIS_PASSWORD));
        arguments.addAll(List.of(command));
        assertThat(REDIS.execInContainer(arguments.toArray(String[]::new)).getStdout()).contains("OK");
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
