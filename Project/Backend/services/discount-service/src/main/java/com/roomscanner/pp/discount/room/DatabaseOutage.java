package com.roomscanner.pp.discount.room;

import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * Whether a failure means the database is temporarily unavailable, so the same room event is worth trying again
 * (#106 review), and a REST request gets a retryable 503 (#313). The whole cause chain is read, including suppressed exceptions, because Spring does not always put
 * the outage on top: a connection lost in the middle of a transaction surfaces as {@code JpaSystemException}
 * ("Application exception overridden by rollback exception") with Hibernate's {@code TransactionException} or the
 * driver's SQL state underneath.
 *
 * <p>SQL states follow Booking's {@code TemporarySqlStates} (#184): classes 08 (connection), 53 (resources) and 57
 * (shutdown or cancel), plus 25006 (read-only during failover), 40001, 40P01 and 55P03. Any other failure (a bad
 * statement, a constraint, a bug) is deterministic and is not retried.
 */
public final class DatabaseOutage {

    private DatabaseOutage() {}

    public static boolean isOutage(Throwable failure) {
        Deque<Throwable> pending = new ArrayDeque<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (failure != null) {
            pending.push(failure); // ArrayDeque refuses null
        }
        while (!pending.isEmpty()) {
            Throwable current = pending.pop();
            if (!seen.add(current)) {
                continue;
            }
            if (isOutageType(current)) {
                return true;
            }
            if (current.getCause() != null) {
                pending.push(current.getCause());
            }
            for (Throwable suppressed : current.getSuppressed()) {
                pending.push(suppressed);
            }
        }
        return false;
    }

    private static boolean isOutageType(Throwable failure) {
        return failure instanceof TransientDataAccessException
                || failure instanceof RecoverableDataAccessException
                || failure instanceof DataAccessResourceFailureException
                || failure instanceof CannotCreateTransactionException
                || failure instanceof SQLTransientException
                || failure instanceof SQLRecoverableException
                || failure instanceof org.hibernate.TransactionException
                || failure instanceof SQLException sql && isTemporaryState(sql.getSQLState());
    }

    static boolean isTemporaryState(String state) {
        if (state == null || state.length() < 2) {
            return false;
        }
        return switch (state.substring(0, 2)) {
            case "08", "53", "57" -> true;
            default -> state.equals("25006") || state.equals("40001") || state.equals("40P01") || state.equals("55P03");
        };
    }
}
