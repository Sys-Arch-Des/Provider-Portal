package com.roomscanner.pp.account;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs one transaction on the shard that holds an account. */
@Component
final class AccountShardTransactions {
    private final Map<String, Shard> shards;

    AccountShardTransactions(AccountShardDataSources accountShards) {
        var stores = new HashMap<String, Shard>();
        accountShards.byDestination().forEach((destination, source) -> stores.put(destination,
                new Shard(new JdbcTemplate(source), new TransactionTemplate(new JdbcTransactionManager(source)))));
        shards = Map.copyOf(stores);
    }

    <T> T on(String destination, Function<JdbcTemplate, T> work) {
        Shard shard = shards.get(destination);
        if (shard == null) throw new DataRetrievalFailureException("Account destination is not configured");
        return shard.tx().execute(status -> work.apply(shard.jdbc()));
    }

    private record Shard(JdbcTemplate jdbc, TransactionTemplate tx) {}
}
