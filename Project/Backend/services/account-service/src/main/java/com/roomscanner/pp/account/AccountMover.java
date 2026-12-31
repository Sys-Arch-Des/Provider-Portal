package com.roomscanner.pp.account;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import com.roomscanner.pp.account.ProfileService.ProfileFailure;

/**
 * Country transfer (M2-28c): moves a whole account to the shard of its new country of residence.
 *
 * <p>The steps, each recorded in {@code account_move}:
 * <ol>
 *   <li>REQUESTED: the move is saved in the directory. Only one unfinished move per account is allowed.</li>
 *   <li>FENCED: the source guard stops edits, sign-in and sessions. The account's rows are read in the same
 *       transaction, so the copy matches what was fenced.</li>
 *   <li>COPIED: the rows and the edit are saved on the destination behind a STAGED guard.</li>
 *   <li>SWITCHED: {@code account_placement} names the destination, so email and phone sign-in go there. This is
 *       the commit point: before it the move is rolled back, after it the move is finished.</li>
 *   <li>CLEANED: the destination serves the account, the source keeps only a MOVED guard, and then the destination
 *       publishes the profile for Search.</li>
 * </ol>
 * A rollback deletes the staged copy and serves the source again, unchanged. {@link #recoverMoves()} finishes or
 * rolls back a move that stopped part-way.
 */
@Component
final class AccountMover {
    /** Every shard table that holds an account's rows, in foreign key order. The guard is handled separately. */
    static final List<String> ACCOUNT_TABLES = List.of("provider_account", "provider_logo", "activation_challenge",
            "activation_send", "resend_request", "app_session", "failed_login", "shard_registration_outcome",
            "profile_edit");
    private static final Logger log = LoggerFactory.getLogger(AccountMover.class);
    private static final int RECOVERY_BATCH_SIZE = 20;
    private static final List<String> UNSWITCHED = List.of("REQUESTED", "FENCED", "COPIED");

    private final JdbcTemplate directory;
    private final TransactionTemplate directoryTx;
    private final Map<String, JdbcTemplate> shards;
    private final Map<String, TransactionTemplate> shardTx;
    private final RedisLoginRouteResolver routes;
    private final ProviderProfileEvents profileEvents;

    AccountMover(@Qualifier("directoryDataSource") DataSource directory,
                 @Qualifier("shard1DataSource") DataSource shard1,
                 @Qualifier("shard2DataSource") DataSource shard2, RedisLoginRouteResolver routes,
                 ProviderProfileEvents profileEvents) {
        this.routes = routes;
        this.profileEvents = profileEvents;
        this.directory = new JdbcTemplate(directory);
        directoryTx = new TransactionTemplate(new JdbcTransactionManager(directory));
        shards = Map.of("shard-1", new JdbcTemplate(shard1), "shard-2", new JdbcTemplate(shard2));
        shardTx = Map.of("shard-1", new TransactionTemplate(new JdbcTransactionManager(shard1)),
                "shard-2", new TransactionTemplate(new JdbcTransactionManager(shard2)));
    }

    /** Saves a REQUESTED move. 423 if the account is already being moved. */
    Move begin(UUID accountId, String source, String target, String country) {
        UUID moveId = UUID.randomUUID();
        try {
            return directoryTx.execute(status -> {
                long generation = directory.queryForObject(
                        "SELECT coalesce(max(generation), 0) + 1 FROM account_move WHERE account_id = ?",
                        Long.class, accountId);
                directory.update("""
                        INSERT INTO account_move (move_id, account_id, requested_country, source_shard_id,
                                                  destination_shard_id, generation, state)
                        VALUES (?, ?, ?, (SELECT shard_id FROM shard WHERE destination_ref = ?),
                                (SELECT shard_id FROM shard WHERE destination_ref = ?), ?, 'REQUESTED')
                        """, moveId, accountId, country, source, target, generation);
                return new Move(moveId, accountId, generation, source, target);
            });
        } catch (DuplicateKeyException e) {
            throw ProfileFailure.migrating();
        }
    }

    /**
     * Fences the source and reads every row of the account. Runs in the caller's source transaction, after the
     * account and its guard are locked.
     */
    Snapshot fence(JdbcTemplate source, Move move) {
        int fenced = source.update("""
                UPDATE shard_account_guard SET mode = 'FENCED', move_id = ?, generation = ?
                 WHERE account_id = ? AND mode = 'SERVING'
                """, move.moveId(), move.generation(), move.accountId());
        if (fenced != 1) throw ProfileFailure.migrating();
        var rows = new LinkedHashMap<String, List<String>>();
        for (String table : ACCOUNT_TABLES) {
            rows.put(table, source.queryForList(
                    "SELECT row_to_json(t)::text FROM " + table + " t WHERE account_id = ?",
                    String.class, move.accountId()));
        }
        return new Snapshot(rows);
    }

    /**
     * Copies the fenced account to the destination, applies the edit there, then switches the placement. Returns
     * the edit's result once the switch is saved, even if the clean-up after it fails. Rolls the move back and
     * rethrows if anything before the switch fails.
     */
    <T> T complete(Move move, Snapshot snapshot, Function<JdbcTemplate, T> applyEdit) {
        T result;
        try {
            advance(move, List.of("REQUESTED"), "FENCED");
            result = shardTx.get(move.target()).execute(status -> {
                stage(shards.get(move.target()), move, snapshot);
                return applyEdit.apply(shards.get(move.target()));
            });
            advance(move, List.of("FENCED"), "COPIED");
            switchPlacement(move);
        } catch (RuntimeException e) {
            rollBack(move);
            throw e;
        }
        finish(move);
        return result;
    }

    /** Ends a move that turned out not to be needed, for example a repeated request. Nothing was fenced. */
    void abandon(Move move) {
        rollBack(move);
    }

    /**
     * Undoes everything before the switch: deletes the staged copy and serves the source again. Safe to run twice
     * and alongside a request that is still moving the account, because each step checks the move ID and state.
     * A failure leaves the move for {@link #recoverMoves()}.
     */
    void rollBack(Move move) {
        try {
            var states = new ArrayList<>(UNSWITCHED);
            states.add("ROLLING_BACK");
            // Already rolled back, perhaps by the recovery job while this request was still fencing: undo again,
            // because the fence or the copy may have landed after that rollback. Never undo a switched move.
            if (!advance(move, states, "ROLLING_BACK") && !"ROLLED_BACK".equals(state(move))) return;
            shardTx.get(move.target()).executeWithoutResult(status -> unstage(shards.get(move.target()), move));
            shards.get(move.source()).update("""
                    UPDATE shard_account_guard SET mode = 'SERVING', move_id = NULL
                     WHERE account_id = ? AND move_id = ? AND mode = 'FENCED'
                    """, move.accountId(), move.moveId());
            advance(move, List.of("ROLLING_BACK"), "ROLLED_BACK");
        } catch (DataAccessException | TransactionException e) {
            log.warn("Account move {} is left for the recovery job to roll back: {}", move.moveId(),
                    e.getClass().getSimpleName());
        }
    }

    /**
     * After the switch: delete the saved email route, serve the destination, then delete the source rows and keep a
     * MOVED guard there, and last publish the profile. On each shard the account row is locked before the guard, in the
     * same order as a profile edit, so the two never deadlock.
     *
     * <p>The profile is published last (M2-67): each shard sends its own events, so an old one that still waits on the
     * source must be gone before Search can be told the new details. If the source is down, the destination serves the
     * account all the same and {@link #recoverMoves()} publishes later.
     */
    void finish(Move move) {
        try {
            directory.queryForList("""
                    SELECT identifier_value FROM login_directory_entry
                     WHERE account_id = ? AND identifier_type = 'EMAIL' AND state = 'CURRENT'
                    """, String.class, move.accountId()).forEach(routes::forget);
            shardTx.get(move.target()).executeWithoutResult(status -> {
                JdbcTemplate target = shards.get(move.target());
                lockAccount(target, move.accountId());
                target.update("""
                        UPDATE shard_account_guard SET mode = 'SERVING'
                         WHERE account_id = ? AND move_id = ? AND mode = 'STAGED'
                        """, move.accountId(), move.moveId());
            });
            shardTx.get(move.source()).executeWithoutResult(status -> {
                JdbcTemplate source = shards.get(move.source());
                lockAccount(source, move.accountId());
                int guard = source.update("""
                        UPDATE shard_account_guard SET mode = 'MOVED'
                         WHERE account_id = ? AND move_id = ? AND mode IN ('FENCED', 'MOVED')
                        """, move.accountId(), move.moveId());
                if (guard == 1) {
                    deleteRows(source, move.accountId());
                    profileEvents.dropWaiting(source, move.accountId());
                }
            });
            // A slow request can get here after the recovery job finished this move, and the next move may have started.
            if (!"SWITCHED".equals(state(move))) return;
            shardTx.get(move.target()).executeWithoutResult(status -> {
                JdbcTemplate target = shards.get(move.target());
                // Until this commits, the next move cannot read the account: its copy would repeat this event's version.
                lockAccount(target, move.accountId());
                if (serves(target, move)) profileEvents.publish(target, move.accountId());
            });
            advance(move, List.of("SWITCHED"), "CLEANED");
        } catch (DataAccessException | TransactionException e) {
            log.warn("Account move {} is switched; the recovery job finishes the clean-up: {}", move.moveId(),
                    e.getClass().getSimpleName());
        }
    }

    /** Every minute: a move whose last step is more than a minute old stopped part-way. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    synchronized void recoverMoves() {
        List<OpenMove> open;
        try {
            open = directory.query("""
                    SELECT m.move_id, m.account_id, m.generation, m.state, src.destination_ref AS source,
                           dst.destination_ref AS target
                      FROM account_move m
                      JOIN shard src ON src.shard_id = m.source_shard_id
                      JOIN shard dst ON dst.shard_id = m.destination_shard_id
                     WHERE m.state NOT IN ('CLEANED', 'ROLLED_BACK') AND m.updated_at <= now() - interval '1 minute'
                     ORDER BY m.updated_at LIMIT ?
                    """, (rs, row) -> new OpenMove(new Move(rs.getObject("move_id", UUID.class),
                            rs.getObject("account_id", UUID.class), rs.getLong("generation"), rs.getString("source"),
                            rs.getString("target")), rs.getString("state")), RECOVERY_BATCH_SIZE);
        } catch (DataAccessException e) {
            log.warn("Account move recovery could not read the directory: {}", e.getClass().getSimpleName());
            return;
        }
        for (OpenMove stopped : open) {
            if (!shards.containsKey(stopped.move().source()) || !shards.containsKey(stopped.move().target())) continue;
            if ("SWITCHED".equals(stopped.state())) finish(stopped.move());
            else rollBack(stopped.move());
        }
    }

    /**
     * The answer to a change that finds no active account on this shard. The guard stays behind after a move, so an
     * account that moved after its shard was read gets the retryable 423, and the next try finds the new shard.
     */
    static ProfileFailure missing(JdbcTemplate shard, UUID accountId) {
        return Boolean.TRUE.equals(shard.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM shard_account_guard WHERE account_id = ? AND mode IN ('MOVED', 'RETIRED'))
                """, Boolean.class, accountId)) ? ProfileFailure.migrating() : ProfileFailure.notFound();
    }

    /** Replaces any earlier copy of this account on the destination, behind a STAGED guard. */
    private void stage(JdbcTemplate target, Move move, Snapshot snapshot) {
        var guard = target.query("SELECT mode, generation FROM shard_account_guard WHERE account_id = ? FOR UPDATE",
                (rs, row) -> Map.entry(rs.getString("mode"), rs.getLong("generation")), move.accountId())
                .stream().findFirst().orElse(null);
        if (guard != null) {
            // SERVING or FENCED would mean the account already lives here; never overwrite it.
            if (!List.of("STAGED", "MOVED", "RETIRED").contains(guard.getKey())) {
                throw new IllegalStateException("Account " + move.accountId() + " is " + guard.getKey() + " on "
                        + move.target());
            }
            // A newer move owns this copy; a late step of an older one must not replace it.
            if (guard.getValue() > move.generation()) throw ProfileFailure.migrating();
        }
        target.update("""
                INSERT INTO shard_account_guard (account_id, generation, move_id, mode) VALUES (?, ?, ?, 'STAGED')
                ON CONFLICT (account_id) DO UPDATE SET generation = EXCLUDED.generation, move_id = EXCLUDED.move_id,
                                                       mode = 'STAGED'
                """, move.accountId(), move.generation(), move.moveId());
        deleteRows(target, move.accountId());
        snapshot.rows().forEach((table, rows) -> {
            for (String row : rows) {
                target.update("INSERT INTO " + table + " SELECT * FROM json_populate_record(NULL::" + table
                        + ", CAST(? AS json))", row);
            }
        });
    }

    private void unstage(JdbcTemplate target, Move move) {
        int guard = target.update("""
                UPDATE shard_account_guard SET mode = 'RETIRED' WHERE account_id = ? AND move_id = ? AND mode = 'STAGED'
                """, move.accountId(), move.moveId());
        if (guard == 1) deleteRows(target, move.accountId());
    }

    /** Locks the account row if the shard still has it. A repeated clean-up finds none and goes on. */
    private static void lockAccount(JdbcTemplate shard, UUID accountId) {
        shard.queryForList("SELECT account_id FROM provider_account WHERE account_id = ? FOR UPDATE", UUID.class,
                accountId);
    }

    /** The next move of the account puts its own ID in the guard. */
    private static boolean serves(JdbcTemplate shard, Move move) {
        return Boolean.TRUE.equals(shard.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM shard_account_guard WHERE account_id = ? AND move_id = ? AND mode = 'SERVING')
                """, Boolean.class, move.accountId(), move.moveId()));
    }

    private static void deleteRows(JdbcTemplate shard, UUID accountId) {
        for (String table : ACCOUNT_TABLES.reversed()) {
            shard.update("DELETE FROM " + table + " WHERE account_id = ?", accountId);
        }
    }

    /** The commit point: sign-in and the profile follow the placement from here on. */
    private void switchPlacement(Move move) {
        directoryTx.executeWithoutResult(status -> {
            if (!advance(move, List.of("COPIED"), "SWITCHED")) throw ProfileFailure.migrating();
            int placed = directory.update("""
                    UPDATE account_placement SET shard_id = (SELECT shard_id FROM shard WHERE destination_ref = ?)
                     WHERE account_id = ? AND shard_id = (SELECT shard_id FROM shard WHERE destination_ref = ?)
                    """, move.target(), move.accountId(), move.source());
            if (placed != 1) throw new IllegalStateException("Account " + move.accountId() + " is not on " + move.source());
        });
    }

    private String state(Move move) {
        return directory.queryForObject("SELECT state FROM account_move WHERE move_id = ?", String.class, move.moveId());
    }

    /** Moves the state on only from one of the expected states, so a request and the recovery job never both win. */
    private boolean advance(Move move, List<String> from, String to) {
        int updated = directory.update("""
                UPDATE account_move SET state = ?, updated_at = now() WHERE move_id = ? AND state = ANY (?)
                """, to, move.moveId(), from.toArray(String[]::new));
        if (updated == 1) return true;
        if (List.of("FENCED", "COPIED").contains(to)) throw ProfileFailure.migrating();
        return false;
    }

    record Move(UUID moveId, UUID accountId, long generation, String source, String target) {}

    /** The account's rows as JSON, read under the fence, per table in {@link #ACCOUNT_TABLES} order. */
    record Snapshot(Map<String, List<String>> rows) {}

    private record OpenMove(Move move, String state) {}
}
