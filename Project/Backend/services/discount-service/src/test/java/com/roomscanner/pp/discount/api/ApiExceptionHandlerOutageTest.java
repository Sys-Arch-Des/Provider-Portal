package com.roomscanner.pp.discount.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLTransientConnectionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;

/** #313: a database that does not answer gets a retryable 503 with Retry-After; anything else keeps its answer. */
class ApiExceptionHandlerOutageTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void noConnectionFromThePoolIsA503ThatSaysWhenToTryAgain() {
        var noConnection = new CannotCreateTransactionException("Could not open JPA EntityManager",
                new SQLTransientConnectionException("discount - Connection is not available, request timed out after 1000ms."));

        ResponseEntity<ErrorResponse> answer = handler.fallback(noConnection);

        assertThat(answer.getStatusCode().value()).isEqualTo(503);
        assertThat(answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        assertThat(answer.getBody().error().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(answer.getBody().error().retryable()).isTrue();
    }

    /** A connection lost in the middle of a query: Spring puts the outage under a JpaSystemException. */
    @Test
    void anOutageDeepInTheCauseChainIsA503Too() {
        var lost = new JpaSystemException(new RuntimeException("rollback failed",
                new java.sql.SQLException("An I/O error occurred while sending to the backend.", "08006")));

        assertThat(handler.fallback(lost).getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void aBugIsStillA500AndAConstraintStillA409() {
        ResponseEntity<ErrorResponse> bug = handler.fallback(new IllegalStateException("bug"));
        assertThat(bug.getStatusCode().value()).isEqualTo(500);
        assertThat(bug.getHeaders().containsKey(HttpHeaders.RETRY_AFTER)).isFalse();

        assertThat(handler.constraint(new DataIntegrityViolationException("duplicate")).getStatusCode().value()).isEqualTo(409);
    }
}
