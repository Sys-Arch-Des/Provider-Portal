package com.roomscanner.pp.booking.reservation;

import java.util.Objects;
import java.util.UUID;

import com.roomscanner.pp.booking.shard.BookingDatabases;
import com.roomscanner.pp.messaging.KafkaOperations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Asks CP again about money returns and escrow releases without a final result (contract §4.9), so a lost message never
 * leaves one open. The wait doubles from one minute to one hour, and it never gives up: someone still has to get their
 * money. A release goes on after a cancellation too, because CP refunds only once the release has ended.
 */
@Component
class MoneyReturnResend {

    private static final Logger log = LoggerFactory.getLogger(MoneyReturnResend.class);

    private record Due(UUID operation, int attempts) {}

    private final BookingDatabases databases;
    private final MoneyReturn moneyReturn;

    MoneyReturnResend(BookingDatabases databases, MoneyReturn moneyReturn) {
        this.databases = databases;
        this.moneyReturn = moneyReturn;
    }

    @Scheduled(fixedDelayString = "${booking.money-returns.check:PT30S}",
            initialDelayString = "${booking.money-returns.check:PT30S}")
    void sweep() {
        for (var id : databases.shardIds()) {
            try {
                resendDue(databases.shard(id));
            } catch (RuntimeException failure) {
                log.error("Shard {} failed; its open payment operations wait for the next turn", id, failure);
            }
        }
    }

    private void resendDue(JdbcTemplate shard) {
        // A request that still waits in the outbox (Kafka is down) is not sent a second time.
        var due = shard.query("""
                SELECT o.operation_id, o.attempts FROM payment_operation o
                WHERE o.status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')
                  AND o.type IN ('REFUND', 'RETURN_PAYOUT', 'RELEASE')
                  AND o.updated_at <= now() - least(interval '1 hour', interval '1 minute' * power(2, least(o.attempts, 10) - 1))
                  AND NOT EXISTS (SELECT 1 FROM outbox_event e WHERE e.published_at IS NULL AND e.topic = ?
                                  AND e.aggregate_id = o.operation_id::text)
                ORDER BY o.updated_at
                """, (row, index) -> new Due(row.getObject("operation_id", UUID.class), row.getInt("attempts")),
                KafkaOperations.PP_09_PAYMENT_OPERATION.requestTopic());
        var transaction = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(shard.getDataSource())));
        for (Due next : due) {
            try {
                transaction.executeWithoutResult(status -> moneyReturn.resend(shard, next.operation(), next.attempts()));
            } catch (TransactionException | DataAccessResourceFailureException | TransientDataAccessException failure) {
                throw failure; // the database does not answer, so the others would only wait for it too
            } catch (RuntimeException failure) {
                log.error("Failed to send payment operation {} again", next.operation(), failure);
            }
        }
    }
}
