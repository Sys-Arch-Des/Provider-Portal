package com.roomscanner.pp.booking.quote;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.messaging.requestreply.RequestOutcome;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import org.springframework.core.NestedExceptionUtils;

/** One request with a hard time limit and no D1 resends, so PP-08 still answers within CP's 5 s (D24). */
final class SingleAttempt {

    /** Lets the client's own timeout end first, so the log line has the correlationId. */
    private static final Duration MARGIN = Duration.ofMillis(200);

    private SingleAttempt() {}

    /**
     * Blocks for at most {@code limit} plus 200 ms. Do not call it inside a database transaction.
     *
     * @throws QuoteUnavailable no reply in time, or a reply that does not fit {@code replyType}
     */
    static <T> RequestOutcome<T> ask(RequestReplyClient requests, KafkaOperation operation, String key, Object payload,
            Class<T> replyType, Duration limit) {
        String id = operation.id();
        try {
            // The wait is bounded too: right after a start the first send can wait for the reply listener.
            RequestOutcome<T> outcome = requests
                    .request(operation, key, payload, replyType, new RetryPolicy(0, limit))
                    .get(limit.plus(MARGIN).toMillis(), TimeUnit.MILLISECONDS);
            if (outcome instanceof RequestOutcome.Unknown<T>) {
                throw new QuoteUnavailable(id + " got no reply in time" + correlation(outcome));
            }
            return outcome;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new QuoteUnavailable(id + " was interrupted");
        } catch (TimeoutException e) {
            throw new QuoteUnavailable(id + " got no reply in time");
        } catch (ExecutionException e) {
            throw new QuoteUnavailable(id + " reply does not match the contract ("
                    + NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName() + ")"); // the message can carry customer data
        } catch (IllegalStateException e) {
            throw new QuoteUnavailable(id + " not sent: the messaging client is closed");
        }
    }

    static String correlation(RequestOutcome<?> outcome) {
        return " (correlationId " + outcome.correlationId() + ")";
    }
}
