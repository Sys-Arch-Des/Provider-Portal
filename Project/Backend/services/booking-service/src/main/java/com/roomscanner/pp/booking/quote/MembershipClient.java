package com.roomscanner.pp.booking.quote;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.RetryPolicy;
import com.roomscanner.pp.messaging.requestreply.RequestOutcome;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import org.springframework.stereotype.Component;

/**
 * Asks CP for a customer's membership (CP-04). Every call asks CP: the answer belongs to one quote and is never
 * cached. Messages carry the correlationId only, not the customer.
 */
@Component
class MembershipClient {

    /** D24: 2 s and one attempt, so PP-08 still answers within CP's 5 s. The D1 resends do not apply here. */
    static final RetryPolicy ONE_ATTEMPT = new RetryPolicy(0, Duration.ofSeconds(2));

    private final RequestReplyClient requests;

    MembershipClient(RequestReplyClient requests) {
        this.requests = requests;
    }

    /**
     * Blocks for at most 2 s. Do not call it inside a database transaction.
     *
     * @throws QuoteRejected    {@code CUSTOMER_NOT_FOUND}: CP does not know the customer
     * @throws QuoteUnavailable CP did not answer in time, or its answer cannot be used
     */
    CustomerMembership lookUp(String customerId) {
        return switch (ask(customerId)) {
            case RequestOutcome.Success<CustomerMembership> reply -> verified(customerId, reply);
            case RequestOutcome.ErrorReply<CustomerMembership> reply -> {
                if ("CUSTOMER_NOT_FOUND".equals(reply.error().code())) {
                    throw new QuoteRejected("CUSTOMER_NOT_FOUND", "Customer not found");
                }
                throw new QuoteUnavailable("CP-04 answered " + reply.error().code() + correlation(reply));
            }
            case RequestOutcome.Unknown<CustomerMembership> none ->
                    throw new QuoteUnavailable("CP-04 got no reply in time" + correlation(none));
        };
    }

    private RequestOutcome<CustomerMembership> ask(String customerId) {
        try {
            // The wait is bounded too: right after a start the first send can wait for the reply listener.
            return requests.request(KafkaOperations.CP_04_MEMBERSHIP, customerId, Map.of("customerId", customerId),
                            CustomerMembership.class, ONE_ATTEMPT)
                    .get(ONE_ATTEMPT.replyTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new QuoteUnavailable("CP-04 was interrupted");
        } catch (TimeoutException e) {
            throw new QuoteUnavailable("CP-04 got no reply in time");
        } catch (ExecutionException e) {
            throw new QuoteUnavailable("CP-04 reply does not match the contract");
        } catch (IllegalStateException e) {
            throw new QuoteUnavailable("CP-04 not sent: the messaging client is closed");
        }
    }

    private static CustomerMembership verified(String customerId, RequestOutcome.Success<CustomerMembership> reply) {
        CustomerMembership data = reply.data();
        if (data == null || data.membership() == null || !customerId.equals(data.customerId())) {
            throw new QuoteUnavailable("CP-04 reply has no membership for this customer" + correlation(reply));
        }
        return data;
    }

    private static String correlation(RequestOutcome<?> outcome) {
        return " (correlationId " + outcome.correlationId() + ")";
    }
}
