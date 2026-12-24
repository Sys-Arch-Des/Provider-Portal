package com.roomscanner.pp.account;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AccountDatabaseProperties.class)
class AccountDatabaseConfiguration {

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
    AccountDatabaseMigrator accountDatabaseMigrator(
            @Qualifier("directoryDataSource") DataSource directory,
            @Qualifier("shard1DataSource") DataSource shard1,
            @Qualifier("shard2DataSource") DataSource shard2) {
        return new AccountDatabaseMigrator(directory, shard1, shard2);
    }

    private static HikariDataSource dataSource(
            String poolName, AccountDatabaseProperties.ConnectionSettings settings) {
        var dataSource = new HikariDataSource();
        dataSource.setPoolName(poolName);
        dataSource.setJdbcUrl(settings.url());
        dataSource.setUsername(settings.username());
        dataSource.setPassword(settings.password());
        return dataSource;
    }
}
