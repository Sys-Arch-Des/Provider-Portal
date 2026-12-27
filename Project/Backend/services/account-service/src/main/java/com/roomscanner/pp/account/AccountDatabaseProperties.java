package com.roomscanner.pp.account;

import java.util.HashSet;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@ConfigurationProperties("account.database")
@Validated
record AccountDatabaseProperties(
        @NotNull @Valid ConnectionSettings directory,
        @NotNull @Valid ConnectionSettings shard1,
        @NotNull @Valid ConnectionSettings shard2) {

    void validateDistinctTargets() {
        var urls = List.of(directory.url(), shard1.url(), shard2.url());
        if (new HashSet<>(urls).size() != urls.size()) {
            throw new IllegalArgumentException("Account directory and shard JDBC URLs must be distinct");
        }
    }

    record ConnectionSettings(@NotBlank String url, @NotBlank String username, @NotBlank String password) {
        @Override
        public String toString() {
            return "ConnectionSettings[url=<redacted>, username=" + username + ", password=<redacted>]";
        }
    }
}
