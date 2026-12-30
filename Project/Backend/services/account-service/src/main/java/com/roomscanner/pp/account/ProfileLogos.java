package com.roomscanner.pp.account;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.roomscanner.pp.account.ProfileService.LogoView;
import com.roomscanner.pp.account.ProfileService.ProfileFailure;

/**
 * The provider's logo (M2-28d, PP-PROFILE-M01). The processed WebP is stored on the account's shard in
 * {@code provider_logo}, so it moves with the account ({@link AccountMover#ACCOUNT_TABLES}) and every instance can
 * serve it. The logo is its own resource: an upload does not change the profile version.
 */
@Service
final class ProfileLogos {
    private final JdbcTemplate directory;
    private final Map<String, JdbcTemplate> shards;
    private final Map<String, TransactionTemplate> shardTx;
    private final LogoImages images;
    private final ObjectMapper json;
    private final ProviderProfileEvents profileEvents;

    ProfileLogos(@Qualifier("directoryDataSource") DataSource directory,
                 @Qualifier("shard1DataSource") DataSource shard1,
                 @Qualifier("shard2DataSource") DataSource shard2,
                 LogoImages images, ObjectMapper json, ProviderProfileEvents profileEvents) {
        this.directory = new JdbcTemplate(directory);
        shards = Map.of("shard-1", new JdbcTemplate(shard1), "shard-2", new JdbcTemplate(shard2));
        shardTx = Map.of("shard-1", new TransactionTemplate(new JdbcTransactionManager(shard1)),
                "shard-2", new TransactionTemplate(new JdbcTransactionManager(shard2)));
        this.images = images;
        this.json = json;
        this.profileEvents = profileEvents;
    }

    /** The path browsers load the logo from, through the Gateway. A new upload gets a new ID, so it can be cached. */
    static String url(UUID accountId, UUID logoId) {
        return "/api/v1/providers/" + accountId + "/logo/" + logoId + ".webp";
    }

    /**
     * PUT /api/v1/providers/me/logo. The image is checked and processed before the database is touched. The new logo
     * then replaces the old one and {@code provider_account.logo} in one shard transaction, so any failure keeps the
     * current logo.
     */
    LogoView upload(UUID accountId, byte[] file) {
        LogoImages.Encoded image = images.process(file);
        String destination = destination(accountId).orElseThrow(ProfileFailure::notFound);
        JdbcTemplate shard = shards.get(destination);
        TransactionTemplate tx = shardTx.get(destination);
        if (shard == null || tx == null) throw ProfileFailure.unavailable();

        UUID logoId = UUID.randomUUID();
        LogoView logo = new LogoView(url(accountId, logoId), image.width(), image.height(), image.bytes().length);
        tx.executeWithoutResult(status -> {
            // The same lock order as a profile edit, so an upload and a move's fence never interleave.
            String mode = shard.query("""
                    SELECT g.mode
                      FROM provider_account a
                      JOIN shard_account_guard g ON g.account_id = a.account_id
                     WHERE a.account_id = ? AND a.account_status = 'ACTIVE'
                       FOR UPDATE OF a, g
                    """, (rs, row) -> rs.getString("mode"), accountId).stream().findFirst()
                    .orElseThrow(() -> AccountMover.missing(shard, accountId));
            if (!"SERVING".equals(mode)) throw ProfileFailure.migrating();

            shard.update("DELETE FROM provider_logo WHERE account_id = ?", accountId);
            shard.update("INSERT INTO provider_logo (logo_id, account_id, content, width, height) VALUES (?, ?, ?, ?, ?)",
                    logoId, accountId, image.bytes(), image.width(), image.height());
            shard.update("UPDATE provider_account SET logo = CAST(? AS jsonb) WHERE account_id = ?",
                    write(logo), accountId);
            profileEvents.publish(shard, accountId);
        });
        return logo;
    }

    /**
     * GET /api/v1/providers/{accountId}/logo/{logoId}.webp. Read from the shard the placement names. The guard is not
     * checked: a move copies the row before the switch and deletes the source copy only after it.
     */
    Optional<byte[]> content(UUID accountId, UUID logoId) {
        return destination(accountId).map(shards::get).flatMap(shard -> shard.query(
                "SELECT content FROM provider_logo WHERE account_id = ? AND logo_id = ?",
                (rs, row) -> rs.getBytes("content"), accountId, logoId).stream().findFirst());
    }

    private Optional<String> destination(UUID accountId) {
        return directory.query("""
                SELECT s.destination_ref
                  FROM account_placement p
                  JOIN shard s ON s.shard_id = p.shard_id
                 WHERE p.account_id = ? AND p.status = 'PLACED'
                """, (rs, row) -> rs.getString("destination_ref"), accountId).stream().findFirst();
    }

    private String write(LogoView logo) {
        try {
            return json.writeValueAsString(logo);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot store the logo", e);
        }
    }
}
