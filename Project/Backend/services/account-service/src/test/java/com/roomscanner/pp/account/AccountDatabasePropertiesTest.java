package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import org.junit.jupiter.api.Test;

class AccountDatabasePropertiesTest {

    @Test
    void acceptsThreeSeparateJdbcTargets() {
        var properties = new AccountDatabaseProperties(
                target("account_directory"), target("account_shard_1"), target("account_shard_2"));

        assertThatCode(properties::validateDistinctTargets).doesNotThrowAnyException();
    }

    @Test
    void rejectsShardsWithTheSameJdbcTarget() {
        var repeatedShard = target("account_shard_1");
        var properties = new AccountDatabaseProperties(target("account_directory"), repeatedShard, repeatedShard);

        assertThatIllegalArgumentException().isThrownBy(properties::validateDistinctTargets)
                .withMessage("Account directory and shard JDBC URLs must be distinct");
    }

    @Test
    void leavesCredentialsOutOfConnectionDiagnostics() {
        var connection = new AccountDatabaseProperties.ConnectionSettings(
                "jdbc:postgresql://localhost:5432/account?password=url-secret", "account_test", "password-secret");
        assertThat(connection.toString()).contains("account_test")
                .doesNotContain("url-secret", "password-secret");
    }

    /** The gateway waits 5 seconds for a sign-in and blames a longer silence on this instance (PP-LOGIN-U06). */
    @Test
    void anUnreachableDatabaseIsReportedBeforeTheGatewayGivesUpOnTheInstance() {
        var properties = new AccountDatabaseProperties(
                target("account_directory"), target("account_shard_1"), target("account_shard_2"));
        var configuration = new AccountDatabaseConfiguration();

        try (var directory = configuration.directoryDataSource(properties);
                var shard1 = configuration.shard1DataSource(properties);
                var shard2 = configuration.shard2DataSource(properties)) {
            assertThat(List.of(directory, shard1, shard2))
                    .allSatisfy(pool -> assertThat(pool.getConnectionTimeout()).isLessThanOrEqualTo(3_000));
        }
    }

    private static AccountDatabaseProperties.ConnectionSettings target(String database) {
        return new AccountDatabaseProperties.ConnectionSettings(
                "jdbc:postgresql://localhost:5432/" + database, "account_test", "test-only-password");
    }
}
