package com.roomscanner.pp.booking.quote;

import java.time.Duration;
import java.util.Map;

import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.requestreply.RequestOutcome;
import com.roomscanner.pp.messaging.requestreply.RequestReplyClient;
import org.springframework.stereotype.Component;

/**
 * Asks CP for a customer's membership (CP-04). Every call asks CP: the answer belongs to one quote and is never
 * cached. Messages carry the correlationId only, not the customer.
 */
@Component
class MembershipClient {

    private static final Duration LIMIT = Duration.ofSeconds(2); // D24

    private final RequestReplyClient requests;

    MembershipClient(RequestReplyClient requests) {
        this.requests = requests;
    }

    /**
     * Blocks for about 2 s at most. Do not call it inside a database transaction.
     *
     * @throws QuoteRejected    {@code CUSTOMER_NOT_FOUND}: CP does not know the customer
     * @throws QuoteUnavailable CP did not answer in time, or its answer cannot be used
     */
    CustomerMembership lookUp(String customerId) {
        var outcome = SingleAttempt.ask(requests, KafkaOperations.CP_04_MEMBERSHIP, customerId,
                Map.of("customerId", customerId), CustomerMembership.class, LIMIT);
        if (outcome instanceof RequestOutcome.ErrorReply<CustomerMembership> reply) {
            if ("CUSTOMER_NOT_FOUND".equals(reply.error().code())) {
                throw new QuoteRejected("CUSTOMER_NOT_FOUND", "Customer not found");
            }
            throw new QuoteUnavailable("CP-04 answered " + reply.error().code() + SingleAttempt.correlation(reply));
        }
        if (outcome instanceof RequestOutcome.Success<CustomerMembership> reply && reply.data() != null
                && reply.data().membership() != null && customerId.equals(reply.data().customerId())) {
            return reply.data();
        }
        throw new QuoteUnavailable("CP-04 reply has no membership for this customer" + SingleAttempt.correlation(outcome));
    }
}
