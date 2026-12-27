package com.roomscanner.pp.search.request;

import java.time.LocalDate;
import java.util.UUID;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.roomscanner.pp.common.error.ErrorCode;
import com.roomscanner.pp.messaging.EnvelopeCodec;
import com.roomscanner.pp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import com.roomscanner.pp.messaging.KafkaOperations;
import com.roomscanner.pp.messaging.Reply;
import com.roomscanner.pp.messaging.requestreply.RequestResponder;
import com.roomscanner.pp.search.query.ProviderPage;
import com.roomscanner.pp.search.query.ProviderRooms;
import com.roomscanner.pp.search.query.RoomDetail;
import com.roomscanner.pp.search.query.SearchService;
import com.roomscanner.pp.search.query.Stay;
import com.roomscanner.pp.search.query.UnknownProviderException;
import com.roomscanner.pp.search.shard.SearchDatabaseUnavailableException;
import com.roomscanner.pp.search.shard.UnknownCountryException;
import com.roomscanner.pp.search.shard.UnknownRoomException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/** Answers CP's searches (contract §3): providers (PP-01), a provider's rooms (PP-02) and one room (PP-03). */
@Component
class SearchResponder {

    private static final Logger log = LoggerFactory.getLogger(SearchResponder.class);

    private record RoomsPayload(String providerId, SearchPayload criteria) {
    }

    private record RoomPayload(String roomId, LocalDate checkIn, LocalDate checkOut) {
    }

    private final SearchService search;
    private final EnvelopeCodec codec;

    SearchResponder(RequestResponder responder, EnvelopeCodec codec, SearchService search,
            @Qualifier("searchPool") ThreadPoolTaskExecutor searchPool) {
        this.search = search;
        this.codec = codec;
        responder.on(KafkaOperations.PP_01_SEARCH_PROVIDERS, answer(this::findProviders), searchPool);
        responder.on(KafkaOperations.PP_02_LIST_ROOMS, answer(this::findRooms), searchPool);
        responder.on(KafkaOperations.PP_03_GET_ROOM, answer(this::findRoom), searchPool);
    }

    private ProviderPage findProviders(JsonNode payload) {
        SearchPayload request = codec.convert(payload, SearchPayload.class);
        return search.findProviders(request.toCriteria(), request.cursor(), request.pageSize());
    }

    private ProviderRooms findRooms(JsonNode payload) {
        RoomsPayload request = codec.convert(payload, RoomsPayload.class);
        if (request.criteria() == null) {
            throw new IllegalArgumentException("criteria is required");
        }
        var criteria = request.criteria().toCriteria();
        return search.findRooms(id("providerId", request.providerId()), criteria);
    }

    private RoomDetail findRoom(JsonNode payload) {
        RoomPayload request = codec.convert(payload, RoomPayload.class);
        var stay = new Stay(request.checkIn(), request.checkOut());
        return search.findRoom(id("roomId", request.roomId()), stay);
    }

    /** CP treats our IDs as opaque text. One that is not a UUID is no ID of ours, so it becomes one nobody has. */
    private static UUID id(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notOurs) {
            return new UUID(0, 0);
        }
    }

    /** Turns what a search throws into the contract's errors. A database that is down is never an empty result. */
    private static RequestResponder.Handler answer(Function<JsonNode, Object> handler) {
        return payload -> {
            try {
                return Reply.ok(handler.apply(payload));
            } catch (UnknownProviderException e) {
                return Reply.failed("PROVIDER_NOT_FOUND", "Provider not found", false);
            } catch (UnknownRoomException e) {
                return Reply.failed("ROOM_NOT_FOUND", "Room not found", false);
            } catch (InvalidEnvelopeException e) { // a wrong date, number or filter value
                return Reply.failed(ErrorCode.VALIDATION_ERROR, "The search has a value that cannot be read");
            } catch (IllegalArgumentException | UnknownCountryException e) {
                return Reply.failed(ErrorCode.VALIDATION_ERROR, e.getMessage());
            } catch (SearchDatabaseUnavailableException | DataAccessException e) {
                log.warn("A search was not answered: {}", e.toString());
                return Reply.failed(ErrorCode.TEMPORARILY_UNAVAILABLE, "Search is temporarily unavailable");
            }
        };
    }
}
