package com.roomscanner.pp.booking.reservation;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.booking.reservation.MoneyReturnResults.Result;
import com.roomscanner.pp.booking.room.TemporarySqlStates;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.MessageEnvelope;
import com.roomscanner.pp.messaging.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Reads CP's answers to a money return or an escrow release (contract §4.9): the acknowledgement of PP-09, which can
 * already be final after a resend, and the final result (CP-05). A message that cannot be read or stored is thrown to
 * {@code RoomEventErrorHandling}: it waits for a database that is down and sets anything else aside.
 */
@Component
class MoneyReturnListener {

    private static final Logger log = LoggerFactory.getLogger(MoneyReturnListener.class);

    private final MoneyReturnResults results;
    private final EnvelopeCodec codec;

    MoneyReturnListener(MoneyReturnResults results, EnvelopeCodec codec) {
        this.results = results;
        this.codec = codec;
    }

    // Machine 4 lets the pp user read only groups that start with rs.pp.
    @KafkaListener(topics = {Topics.PAYMENT_COMMAND_RESPONSE, Topics.PAYMENT_COMMAND_RESULT},
            groupId = "rs.pp.booking.money-returns")
    void onMessage(String message) {
        MessageEnvelope<JsonNode> envelope = codec.decode(message);
        if (envelope.type().equals(KafkaOperations.CP_05_PAYMENT_OPERATION_RESULT.type())) {
            store(envelope.payload());
        } else if (envelope.type().equals(KafkaOperations.PP_09_PAYMENT_OPERATION.replyType())) {
            if (envelope.payload().hasNonNull("error")) {
                // Our request itself was refused, so CP moved no money for it. The correlation ID is the operation's ID.
                log.error("CP refused payment operation {}: {}", envelope.correlationId(),
                        envelope.payload().at("/error/code").asText());
                return;
            }
            store(envelope.payload().path("data"));
        }
    }

    private void store(JsonNode payload) {
        Result result = codec.convert(payload, Result.class);
        if (result == null || result.operationId() == null || result.idempotencyKey() == null || result.status() == null) {
            throw new InvalidEnvelopeException("A result needs operationId, idempotencyKey and status");
        }
        try {
            results.apply(result);
        } catch (UncategorizedSQLException failure) {
            throw TemporarySqlStates.retryable(failure);
        }
    }
}
