package com.roomscanner.pp.account;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/** Seeds activated local accounts directly, so sign-in tests do not depend on registration. */
@TestComponent
class AccountFixtures {
    static final String PASSWORD = "Example7!";

    final JdbcTemplate directory;
    final JdbcTemplate shard1;
    final JdbcTemplate shard2;
    private final String passwordHash;

    AccountFixtures(@Qualifier("directoryDataSource") DataSource directory,
                    @Qualifier("shard1DataSource") DataSource shard1,
                    @Qualifier("shard2DataSource") DataSource shard2, PasswordEncoder passwords) {
        this.directory = new JdbcTemplate(directory);
        this.shard1 = new JdbcTemplate(shard1);
        this.shard2 = new JdbcTemplate(shard2);
        passwordHash = passwords.encode(PASSWORD);
    }

    record Account(UUID id, String email, String phone, JdbcTemplate shard) {}

    /** Changes only the directory, as a request sees it that read the shard just before a move changed it. */
    void recordShard(Account account, int shardId) {
        directory.update("UPDATE account_placement SET shard_id = ? WHERE account_id = ?", shardId, account.id());
    }

    Account activeAccount(int shardId) {
        UUID attempt = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        String email = id + "@example.test";
        String digits = Integer.toString(ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000));
        String phone = (shardId == 1 ? "+849" : "+141") + digits;
        JdbcTemplate shard = shardId == 1 ? shard1 : shard2;
        directory.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status)
                VALUES (?, 'fixture', 'LOCAL', 'COMPLETE')
                """, attempt);
        directory.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, ?, ?, 'PLACED')
                """, id, shardId, attempt);
        directory.update("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state)
                VALUES ('EMAIL', ?, ?, 'CURRENT'), ('PHONE', ?, ?, 'CURRENT')
                """, email, id, phone, id);
        shard.update("""
                INSERT INTO provider_account (account_id, company_name, address, country_of_residence,
                    email, phone, auth_method, password_hash, account_status)
                VALUES (?, 'Fixture Lodge', '1 Fixture Road', ?, ?, ?, 'LOCAL', ?, 'ACTIVE')
                """, id, shardId == 1 ? "VN" : "US", email, phone, passwordHash);
        shard.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, 'SERVING')", id);
        return new Account(id, email, phone, shard);
    }

    /** An account created with Google. It has no password, and its contact phone is not a sign-in identifier. */
    Account googleAccount(int shardId, String subject) {
        UUID attempt = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        String email = "guest.house+" + id + "@example.test";
        String phone = shardId == 1 ? "+84912345678" : "+14155550123";
        JdbcTemplate shard = shardId == 1 ? shard1 : shard2;
        directory.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status, sso_issuer, sso_subject)
                VALUES (?, 'fixture', 'SSO', 'COMPLETE', ?, ?)
                """, attempt, FakeGoogle.ISSUER, subject);
        directory.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, ?, ?, 'PLACED')
                """, id, shardId, attempt);
        directory.update("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state)
                VALUES ('EMAIL', ?, ?, 'CURRENT')
                """, email, id);
        directory.update("INSERT INTO sso_identity (issuer, subject, account_id) VALUES (?, ?, ?)",
                FakeGoogle.ISSUER, subject, id);
        shard.update("""
                INSERT INTO provider_account (account_id, company_name, address, country_of_residence,
                    email, phone, auth_method, account_status)
                VALUES (?, 'Google Lodge', '2 Fixture Road', ?, ?, ?, 'SSO', 'ACTIVE')
                """, id, shardId == 1 ? "VN" : "US", email, phone);
        shard.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, 'SERVING')", id);
        return new Account(id, email, phone, shard);
    }

    static void registerDatabases(DynamicPropertyRegistry registry, PostgreSQLContainer<?> postgres) {
        for (String target : new String[] {"directory", "shard1", "shard2"}) {
            String database = target.equals("directory") ? "account_directory" : "account_shard_" + target.charAt(5);
            String prefix = "account.database." + target;
            registry.add(prefix + ".url", () -> "jdbc:postgresql://" + postgres.getHost() + ":"
                    + postgres.getMappedPort(5432) + "/" + database);
            registry.add(prefix + ".username", postgres::getUsername);
            registry.add(prefix + ".password", postgres::getPassword);
        }
    }

    /** For test data. The service's own client gives up after 500 ms, which a busy machine can exceed. */
    static LettuceConnectionFactory patientRedis(GenericContainer<?> redis, String password) {
        var server = new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379));
        if (!password.isEmpty()) server.setPassword(password);
        var connection = new LettuceConnectionFactory(server,
                LettuceClientConfiguration.builder().commandTimeout(Duration.ofSeconds(30)).build());
        connection.afterPropertiesSet();
        connection.start();
        return connection;
    }
}
