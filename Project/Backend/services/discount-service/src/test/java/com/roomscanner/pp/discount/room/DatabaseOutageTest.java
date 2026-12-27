package com.roomscanner.pp.discount.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.hibernate.TransactionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;

/** #106 review: which failures DatabaseOutage treats as a temporary outage, as Booking's TemporarySqlStates (#184). */
class DatabaseOutageTest {

    @Test
    void temporarySqlStatesAreOutages() {
        for (String state : new String[] {"08006", "08001", "57P01", "53100", "25006", "40001", "40P01", "55P03"}) {
            assertThat(DatabaseOutage.isOutage(sql(state))).as(state).isTrue();
        }
    }

    @Test
    void deterministicSqlStatesAreNot() {
        for (String state : new String[] {"23505", "42P01", "22P02", "XX000", null}) {
            assertThat(DatabaseOutage.isOutage(sql(state))).as(String.valueOf(state)).isFalse();
        }
        assertThat(DatabaseOutage.isOutage(new DataIntegrityViolationException("duplicate"))).isFalse();
        assertThat(DatabaseOutage.isOutage(new BadSqlGrammarException("apply", "SELECT", new SQLException("x", "42P01"))))
                .isFalse();
        assertThat(DatabaseOutage.isOutage(new IllegalStateException("bug"))).isFalse();
    }

    @Test
    void aConnectionLostMidTransactionIsFoundUnderJpaSystemException() {
        // What Spring throws when the rollback fails after the connection died.
        JpaSystemException masked = new JpaSystemException(new RuntimeException("Application exception overridden by rollback exception",
                new TransactionException("Unable to rollback against JDBC Connection")));
        assertThat(DatabaseOutage.isOutage(masked)).isTrue();

        RuntimeException suppressed = new RuntimeException("rollback failed");
        suppressed.addSuppressed(sql("08006"));
        assertThat(DatabaseOutage.isOutage(suppressed)).isTrue();
    }

    @Test
    void noTransactionBecauseTheDatabaseRefusesConnectionsIsAnOutage() {
        assertThat(DatabaseOutage.isOutage(new CannotCreateTransactionException("Could not open JPA EntityManager",
                sql("57P03")))).isTrue();
    }

    private static UncategorizedSQLException sql(String state) {
        return new UncategorizedSQLException("apply", "INSERT", new SQLException("db", state));
    }
}
