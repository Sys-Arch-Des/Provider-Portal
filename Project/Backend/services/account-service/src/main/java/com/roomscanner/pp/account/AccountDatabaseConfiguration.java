package com.roomscanner.pp.account;

import java.time.Duration;
import java.util.Properties;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AccountDatabaseProperties.class)
class AccountDatabaseConfiguration {

    // Each stays below the gateway's 5 seconds for a sign-in, so a database that is down or frozen is answered with 503
    // and not with silence, which the gateway would blame on this instance (PP-LOGIN-U06).
    private static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(3); // for a usable connection from the pool
    private static final Duration VALIDATION_TIMEOUT = Duration.ofSeconds(1); // to check one that is already in the pool
    private static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(3); // for each answer to a statement
    // For migrations. The same limits as search-service.
    private static final Duration MIGRATION_LOGIN_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MIGRATION_ANSWER_TIMEOUT = Duration.ofSeconds(60); // for each statement

    @Bean
    HikariDataSource directoryDataSource(AccountDatabaseProperties properties) {
        properties.validateDistinctTargets();
        return dataSource("account-directory", properties.directory());
    }

    @Bean
    HikariDataSource shard1DataSource(AccountDatabaseProperties properties) {
        return dataSource("account-shard-1", properties.shard1());
    }

    @Bean
    HikariDataSource shard2DataSource(AccountDatabaseProperties properties) {
        return dataSource("account-shard-2", properties.shard2());
    }

    @Bean
    AccountShardDataSources accountShardDataSources(@Qualifier("shard1DataSource") DataSource shard1,
                                                    @Qualifier("shard2DataSource") DataSource shard2) {
        return new AccountShardDataSources(shard1, shard2);
    }

    @Bean(initMethod = "migrate")
    AccountDatabaseMigrator accountDatabaseMigrator(AccountDatabaseProperties properties) {
        properties.validateDistinctTargets();
        return new AccountDatabaseMigrator(forMigration(properties.directory()),
                forMigration(properties.shard1()), forMigration(properties.shard2()));
    }

    /** Not from the pool: a migration may take longer than a request is allowed to, but a frozen database must end it. */
    private static DataSource forMigration(AccountDatabaseProperties.ConnectionSettings settings) {
        var limits = new Properties();
        limits.setProperty("loginTimeout", String.valueOf(MIGRATION_LOGIN_TIMEOUT.toSeconds()));
        limits.setProperty("socketTimeout", String.valueOf(MIGRATION_ANSWER_TIMEOUT.toSeconds()));
        var dataSource = new DriverManagerDataSource(settings.url(), settings.username(), settings.password());
        dataSource.setConnectionProperties(limits);
        return dataSource;
    }

    private static HikariDataSource dataSource(
            String poolName, AccountDatabaseProperties.ConnectionSettings settings) {
        var dataSource = new HikariDataSource();
        dataSource.setPoolName(poolName);
        dataSource.setJdbcUrl(settings.url());
        dataSource.setUsername(settings.username());
        dataSource.setPassword(settings.password());
        dataSource.setConnectionTimeout(CONNECTION_TIMEOUT.toMillis());
        dataSource.setValidationTimeout(VALIDATION_TIMEOUT.toMillis());
        dataSource.addDataSourceProperty("socketTimeout", String.valueOf(ANSWER_TIMEOUT.toSeconds()));
        return dataSource;
    }
}
