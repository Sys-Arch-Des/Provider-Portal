package com.roomscanner.pp.account;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "eureka.client.enabled=false")
@Testcontainers
class CredentialLookupTest {

    private static final String PASSWORD = "Example7!";
    private static final String PASSWORD_HASH =
            Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8().encode(PASSWORD);

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withInitScript("account-test-databases.sql");

    @Autowired
    private CredentialLookup credentials;

    @Autowired
    private DirectoryLoginRouteResolver routes;

    @MockitoSpyBean
    private PasswordEncoder passwords;

    @Autowired
    @Qualifier("directoryDataSource")
    private DataSource directory;

    @Autowired
    @Qualifier("shard1DataSource")
    private DataSource shard1;

    @Autowired
    @Qualifier("shard2DataSource")
    private DataSource shard2;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registerTarget(registry, "directory", "account_directory");
        registerTarget(registry, "shard1", "account_shard_1");
        registerTarget(registry, "shard2", "account_shard_2");
    }

    @Test
    void emailAndPhoneReachTheSameProviderOnExactlyOneSavedShard() throws SQLException {
        UUID vn = seed(1, "vn-login@example.test", "+84901000501", "LOCAL", "ACTIVE", true);
        UUID us = seed(2, "us-login@example.test", "+12025550502", "LOCAL", "ACTIVE", true);
        var first = mock(DataSource.class, delegatesTo(shard1));
        var second = mock(DataSource.class, delegatesTo(shard2));
        var tracedCredentials = new CredentialLookup(routes, new AccountShardDataSources(first, second), passwords);

        assertThat(tracedCredentials.verify(" VN-LOGIN@EXAMPLE.TEST ", PASSWORD))
                .isEqualTo(authenticated(vn, "shard-1"));
        verify(first).getConnection();
        verifyNoInteractions(second);

        clearInvocations(first);
        assertThat(tracedCredentials.verify(" +84901000501 ", PASSWORD))
                .isEqualTo(authenticated(vn, "shard-1"));
        verify(first).getConnection();
        verifyNoInteractions(second);

        clearInvocations(first);
        assertThat(tracedCredentials.verify("us-login@example.test", PASSWORD))
                .isEqualTo(authenticated(us, "shard-2"));
        verify(second).getConnection();
        verifyNoInteractions(first);

        clearInvocations(second);
        assertThat(tracedCredentials.verify("+12025550502", PASSWORD))
                .isEqualTo(authenticated(us, "shard-2"));
        verify(second).getConnection();
        verifyNoInteractions(first);
    }

    @Test
    void aPhoneTypedWithTheTrunkZeroFindsTheCanonicalNumber() {
        UUID vn = seed(1, "trunk-zero-login@example.test", "+84901000510", "LOCAL", "ACTIVE", true);

        assertThat(credentials.verify("+840901000510", PASSWORD)).isEqualTo(authenticated(vn, "shard-1"));
    }

    @Test
    void theSameProviderCanUsePasswordOnlyAfterActivation() {
        UUID pending = seed(2, "pending@example.test", "+12025550503",
                "LOCAL", "PENDING_ACTIVATION", true);

        assertThat(credentials.verify("pending@example.test", PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(credentials.verify("+12025550503", PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);

        new JdbcTemplate(shard2).update("""
                UPDATE provider_account SET account_status = 'ACTIVE', activated_at = now()
                WHERE account_id = ?
                """, pending);

        assertThat(credentials.verify("pending@example.test", PASSWORD))
                .isEqualTo(authenticated(pending, "shard-2"));
        assertThat(credentials.verify("+12025550503", PASSWORD))
                .isEqualTo(authenticated(pending, "shard-2"));
    }

    @Test
    void rejectsSsoOnlyReservedUnknownAndMalformedRequestsWithoutAttributingPasswordFailures() {
        seed(1, "sso@example.test", "+84901000504", "SSO", "ACTIVE", true);
        seed(2, "reserved@example.test", "+12025550505", "LOCAL", "ACTIVE", false);

        assertThat(credentials.verify("sso@example.test", PASSWORD)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(credentials.verify("+84901000504", PASSWORD)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(credentials.verify("reserved@example.test", PASSWORD)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(credentials.verify("unknown@example.test", PASSWORD)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(credentials.verify("0901000504", PASSWORD)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(credentials.verify("sso@example.test", null)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
    }

    @Test
    void checksPasswordExactlyOnceForEligibleAndIneligibleCandidates() {
        seed(1, "work-pending@example.test", "+84901000601", "LOCAL", "PENDING_ACTIVATION", true);
        seed(1, "work-sso@example.test", "+84901000602", "SSO", "ACTIVE", true);
        UUID active = seed(2, "work-active@example.test", "+12025550603", "LOCAL", "ACTIVE", true);
        seed(2, "work-reserved@example.test", "+12025550607", "LOCAL", "ACTIVE", false);

        for (String identifier : List.of("work-unknown@example.test", "work-pending@example.test",
                "work-sso@example.test", "work-reserved@example.test")) {
            clearInvocations(passwords);
            assertThat(credentials.verify(identifier, PASSWORD)).isEqualTo(CredentialLookup.Rejected.INSTANCE);
            verify(passwords).matches(eq(PASSWORD), anyString());
            verifyNoMoreInteractions(passwords);
        }

        clearInvocations(passwords);
        assertThat(credentials.verify("work-active@example.test", "Wrong7!"))
                .isEqualTo(new CredentialLookup.IncorrectPassword(new LoginRouteResolver.Route(active, "shard-2")));
        verify(passwords).matches("Wrong7!", PASSWORD_HASH);
        verifyNoMoreInteractions(passwords);

        clearInvocations(passwords);
        assertThat(credentials.verify("work-active@example.test", PASSWORD))
                .isEqualTo(authenticated(active, "shard-2"));
        verify(passwords).matches(PASSWORD, PASSWORD_HASH);
        verifyNoMoreInteractions(passwords);
    }

    @Test
    void rejectsReservedIdentifierAndUnplacedAccountIndependently() {
        UUID placed = seed(1, "claim-reserved@example.test", "+84901000604", "LOCAL", "ACTIVE", true);
        UUID unplaced = seed(2, "placement-reserved@example.test", "+12025550605", "LOCAL", "ACTIVE", true);
        var directoryJdbc = new JdbcTemplate(directory);
        directoryJdbc.update("""
                UPDATE login_directory_entry SET state = 'RESERVED'
                 WHERE account_id = ? AND identifier_type = 'EMAIL'
                """, placed);
        directoryJdbc.update("UPDATE account_placement SET status = 'RESERVED' WHERE account_id = ?", unplaced);

        assertThat(credentials.verify("claim-reserved@example.test", PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
        assertThat(credentials.verify("placement-reserved@example.test", PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
    }

    @Test
    void acceptsPasswordAtTheLengthLimitAndRejectsOneMoreCharacterBeforeChecking() {
        UUID local = seed(1, "password-length@example.test", "+84901000606", "LOCAL", "ACTIVE", true);
        String maximum = PASSWORD + "a".repeat(256 - PASSWORD.length());
        new JdbcTemplate(shard1).update("UPDATE provider_account SET password_hash = ? WHERE account_id = ?",
                passwords.encode(maximum), local);

        assertThat(credentials.verify("password-length@example.test", maximum))
                .isEqualTo(authenticated(local, "shard-1"));
        clearInvocations(passwords);
        assertThat(credentials.verify("password-length@example.test", maximum + "a"))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
        verifyNoInteractions(passwords);
    }

    @Test
    void incorrectPasswordsAttributeFailureToTheSameEligibleAccountByEitherIdentifier() {
        UUID local = seed(1, "wrong-password@example.test", "+84901000506", "LOCAL", "ACTIVE", true);
        var wrong = new CredentialLookup.IncorrectPassword(new LoginRouteResolver.Route(local, "shard-1"));

        assertThat(credentials.verify("wrong-password@example.test", "Wrong7!")).isEqualTo(wrong);
        assertThat(credentials.verify("+84901000506", "Wrong7!")).isEqualTo(wrong);
    }

    @Test
    void staleIdentifierAndFencedAccountAreRejectedWithoutProbingAnotherShard() throws SQLException {
        UUID local = seed(1, "old@example.test", "+84901000507", "LOCAL", "ACTIVE", true);
        var shard = new JdbcTemplate(shard1);
        shard.update("UPDATE provider_account SET email = ? WHERE account_id = ?", "new@example.test", local);
        var first = mock(DataSource.class, delegatesTo(shard1));
        var second = mock(DataSource.class, delegatesTo(shard2));
        var tracedCredentials = new CredentialLookup(routes, new AccountShardDataSources(first, second), passwords);

        assertThat(tracedCredentials.verify("old@example.test", PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
        verify(first).getConnection();
        verifyNoInteractions(second);

        shard.update("UPDATE shard_account_guard SET mode = 'FENCED' WHERE account_id = ?", local);
        assertThat(tracedCredentials.verify("+84901000507", PASSWORD))
                .isEqualTo(CredentialLookup.Rejected.INSTANCE);
        verifyNoInteractions(second);
    }

    @Test
    void selectedShardFailureStaysAnAvailabilityErrorWithoutASecondShardProbe() throws SQLException {
        UUID local = seed(2, "outage@example.test", "+12025550508", "LOCAL", "ACTIVE", true);
        var other = mock(DataSource.class);
        var unavailable = mock(DataSource.class);
        when(unavailable.getConnection()).thenThrow(new SQLException("fixture connection unavailable"));
        LoginRouteResolver fixture = identifier -> Optional.of(new LoginRouteResolver.Route(local, "shard-2"));
        var tracedCredentials = new CredentialLookup(fixture, new AccountShardDataSources(other, unavailable), passwords);

        assertThatThrownBy(() -> tracedCredentials.verify("outage@example.test", PASSWORD))
                .isInstanceOf(CannotGetJdbcConnectionException.class);
        verify(unavailable).getConnection();
        verifyNoInteractions(other);
    }

    @Test
    void unconfiguredDestinationIsAnAvailabilityErrorRatherThanARejection() {
        LoginRouteResolver fixture = identifier -> Optional.of(
                new LoginRouteResolver.Route(UUID.randomUUID(), "shard-unknown"));
        var misrouted = new CredentialLookup(fixture, new AccountShardDataSources(shard1, shard2), passwords);

        assertThatThrownBy(() -> misrouted.verify("misrouted@example.test", PASSWORD))
                .isInstanceOf(DataRetrievalFailureException.class);
    }

    private UUID seed(int shardId, String email, String phone, String method, String status, boolean placed) {
        UUID attempt = UUID.randomUUID();
        UUID account = UUID.randomUUID();
        var directoryJdbc = new JdbcTemplate(directory);
        directoryJdbc.update("""
                INSERT INTO registration_attempt (attempt_id, attempt_token_hash, auth_method, status)
                VALUES (?, ?, ?, ?)
                """, attempt, "fixture", method, placed ? "COMPLETE" : "PENDING");
        directoryJdbc.update("""
                INSERT INTO account_placement (account_id, shard_id, registration_attempt_id, status)
                VALUES (?, ?, ?, ?)
                """, account, shardId, attempt, placed ? "PLACED" : "RESERVED");
        directoryJdbc.update("""
                INSERT INTO login_directory_entry (identifier_type, identifier_value, account_id, state)
                VALUES ('EMAIL', ?, ?, ?), ('PHONE', ?, ?, ?)
                """, email, account, placed ? "CURRENT" : "RESERVED", phone, account, placed ? "CURRENT" : "RESERVED");

        var shardJdbc = new JdbcTemplate(shardId == 1 ? shard1 : shard2);
        shardJdbc.update("""
                INSERT INTO provider_account (
                    account_id, company_name, address, country_of_residence, email, phone,
                    auth_method, password_hash, account_status, activated_at
                ) VALUES (?, 'Fixture Lodge', '1 Fixture Road', ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN now() END)
                """, account, shardId == 1 ? "VN" : "US", email, phone, method,
                method.equals("LOCAL") ? PASSWORD_HASH : null, status, status.equals("ACTIVE"));
        shardJdbc.update("INSERT INTO shard_account_guard (account_id, mode) VALUES (?, 'SERVING')", account);
        return account;
    }

    private static CredentialLookup.Authenticated authenticated(UUID id, String destination) {
        return new CredentialLookup.Authenticated(new LoginRouteResolver.Route(id, destination), "RECEPTIONIST");
    }

    private static void registerTarget(DynamicPropertyRegistry registry, String target, String database) {
        String prefix = "account.database." + target;
        registry.add(prefix + ".url", () -> "jdbc:postgresql://"
                + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/" + database);
        registry.add(prefix + ".username", POSTGRES::getUsername);
        registry.add(prefix + ".password", POSTGRES::getPassword);
    }
}
