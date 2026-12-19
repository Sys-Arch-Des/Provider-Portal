package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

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

    private static AccountDatabaseProperties.ConnectionSettings target(String database) {
        return new AccountDatabaseProperties.ConnectionSettings(
                "jdbc:postgresql://localhost:5432/" + database, "account_test", "test-only-password");
    }
}
