package com.roomscanner.pp.booking.room;

import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.booking.shard.ShardUnavailableException;
import com.roomscanner.pp.booking.shard.UnknownRoomException;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.KafkaOperation;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

/**
 * Answers the Room Service's question before it archives a room (PP-BOOKING-CHECK). Every technical problem is a
 * retryable error, so the Room Service never archives on a guess.
 *
 * <p>All requests share one listener, so a topic that the broker refuses would also stop CP's orders. Turn this on only
 * where {@code pp} may read the topic.
 */
@Component
@ConditionalOnProperty("booking.room-check.enabled")
class RoomArchiveResponder {

    private static final Logger log = LoggerFactory.getLogger(RoomArchiveResponder.class);

    /** PP-internal, so not in {@code KafkaOperations}. The Room Service has the same names. */
    static final KafkaOperation CHECK = new KafkaOperation("PP-BOOKING-CHECK",
            "pp.booking.check.request", "booking.check.request", "pp.booking.check.response", "booking.check.response");

    private final RoomArchiveCheck check;

    RoomArchiveResponder(RequestResponder responder, RoomArchiveCheck check,
            @Qualifier("orderPool") ThreadPoolTaskExecutor orderPool) {
        this.check = check;
        responder.on(CHECK, this::answer, orderPool);
    }

    Reply<RoomArchiveCheck.Result> answer(JsonNode payload) {
        UUID room;
        try {
            room = UUID.fromString(payload.path("roomId").textValue());
        } catch (IllegalArgumentException | NullPointerException invalid) {
            return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid roomId");
        }
        JsonNode version = payload.path("sourceVersion");
        if (!version.isIntegralNumber() || !version.canConvertToLong()) {
            return Reply.failed(ErrorCode.VALIDATION_ERROR, "Invalid sourceVersion");
        }
        try {
            return Reply.ok(check.closeIfFree(room, version.longValue()));
        } catch (UnknownRoomException | ShardUnavailableException | DataAccessException | TransactionException failure) {
            log.warn("Room {} was not checked for archiving ({}: {})", room, failure.getClass().getSimpleName(),
                    failure.getMessage());
            return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "The room can't be checked right now");
        }
    }
}
