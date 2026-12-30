package com.roomscanner.pp.account;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.Topics;
import com.roomscanner.pp.messaging.outbox.OutboxWriter;

/**
 * Tells Search what customers see of a provider: name, category and logo (M2-67). An event is saved in the outbox in
 * the transaction of the change it reports, so neither exists without the other; {@link OutboxConfiguration} sends it
 * to Kafka afterwards.
 */
@Component
final class ProviderProfileEvents {
    static final int BATCH_SIZE = 100;
    private static final Logger log = LoggerFactory.getLogger(ProviderProfileEvents.class);

    private final Map<String, JdbcTemplate> shards;
    private final EnvelopeCodec codec;
    private final String publicBaseUrl;

    ProviderProfileEvents(AccountShardDataSources accountShards, EnvelopeCodec codec,
                          @Value("${account.public-base-url}") URI publicBaseUrl) {
        if (publicBaseUrl.getHost() == null || publicBaseUrl.getRawUserInfo() != null
                || publicBaseUrl.getRawQuery() != null || publicBaseUrl.getRawFragment() != null
                || !List.of("https", "http").contains(publicBaseUrl.getScheme())) {
            throw new IllegalArgumentException("Public base URL must be an HTTP(S) URL without credentials or query");
        }
        var templates = new TreeMap<String, JdbcTemplate>();
        accountShards.byDestination().forEach((destination, source) ->
                templates.put(destination, new JdbcTemplate(source)));
        shards = templates;
        this.codec = codec;
        // A stored logo path starts with a slash.
        this.publicBaseUrl = publicBaseUrl.toString().replaceAll("/+$", "");
    }

    /**
     * Saves an event with the current details of an active account. Call it in the shard transaction that changed them,
     * after the change.
     */
    void publish(JdbcTemplate shard, UUID accountId) {
        shard.query("""
                UPDATE provider_account SET event_version = event_version + 1
                 WHERE account_id = ?
                RETURNING coalesce(display_name, company_name) AS name, category, logo->>'url' AS logo_path, event_version
                """, (rs, row) -> new ProviderProfileUpdated(accountId, rs.getString("name"), rs.getString("category"),
                        rs.getString("logo_path") == null ? null : publicBaseUrl + rs.getString("logo_path"),
                        rs.getLong("event_version")), accountId)
                .forEach(profile -> new OutboxWriter(shard, codec).enqueueEvent(Topics.PROFILE_EVENTS,
                        accountId.toString(), ProviderProfileUpdated.TYPE, profile));
    }

    /**
     * Drops the account's events that its old shard has not sent yet, once the new shard has saved a newer one. Each
     * shard sends its own events, so an old one that waits for a retry could otherwise become the last message of the
     * provider on the compacted topic, and a new Search group would read the old details.
     */
    void dropWaiting(JdbcTemplate oldShard, UUID accountId) {
        oldShard.update("DELETE FROM outbox_event WHERE aggregate_id = ? AND topic = ? AND published_at IS NULL",
                accountId.toString(), Topics.PROFILE_EVENTS);
    }

    /**
     * Publishes the active accounts that never were, such as those from before this change. It keeps running, because an
     * instance of the previous release can still activate an account during a deployment.
     */
    @Scheduled(fixedDelayString = "${account.profile-events.publish-missing-interval}",
            initialDelayString = "${account.profile-events.publish-missing-interval}")
    void publishMissing() {
        shards.forEach((destination, shard) -> {
            try {
                var tx = new TransactionTemplate(new JdbcTransactionManager(shard.getDataSource()));
                while (tx.execute(status -> publishBatch(shard)) == BATCH_SIZE) { }
            } catch (DataAccessException | TransactionException e) {
                log.warn("Provider profiles on {} could not be published and are tried again: {}", destination,
                        e.getClass().getSimpleName());
            }
        });
    }

    /**
     * An account behind a fence or a staged copy is left to its move. SKIP LOCKED leaves an account that is being
     * changed or moved right now; the guard is locked too, so a move cannot fence it before this commits.
     */
    private int publishBatch(JdbcTemplate shard) {
        List<UUID> accounts = shard.queryForList("""
                SELECT a.account_id
                  FROM provider_account a
                  JOIN shard_account_guard g ON g.account_id = a.account_id
                 WHERE a.event_version = 0 AND a.account_status = 'ACTIVE' AND g.mode = 'SERVING'
                 ORDER BY a.account_id LIMIT ?
                   FOR UPDATE OF a, g SKIP LOCKED
                """, UUID.class, BATCH_SIZE);
        accounts.forEach(account -> publish(shard, account));
        return accounts.size();
    }
}
