package com.roomscanner.pp.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.LocalDate;
import java.util.UUID;

import com.roomscanner.pp.messaging.EnvelopeCodec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RoomEventListenerTest {

    private final RoomSnapshotApi projector = mock(RoomSnapshotApi.class);
    private final RoomEventListener listener = new RoomEventListener(projector, new EnvelopeCodec());

    @Test
    void roomUpsertedPayloadIsHandedToTheProjector() {
        UUID room = UUID.randomUUID();

        listener.onMessage(envelope("room.upserted", """
                {"roomId":"%s","providerId":"%s","branchId":"%s","name":"Deluxe Double",
                 "status":"ACTIVE","bookable":true,"availableFrom":"2027-01-01","availableUntil":null,
                 "quantity":4,"capacity":2,"pricePerNight":{"amount":1200000,"currency":"VND"},
                 "timezone":"Asia/Ho_Chi_Minh","sourceVersion":3,"countryCode":"VN","amenities":["WIFI"]}
                """.formatted(room, UUID.randomUUID(), UUID.randomUUID())));

        ArgumentCaptor<RoomUpserted> captor = ArgumentCaptor.forClass(RoomUpserted.class);
        verify(projector).apply(captor.capture());
        RoomUpserted applied = captor.getValue();
        assertThat(applied.roomId()).isEqualTo(room);
        assertThat(applied.availableFrom()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(applied.pricePerNight().amount()).isEqualTo(1_200_000L);
        assertThat(applied.sourceVersion()).isEqualTo(3L);
    }

    @Test
    void otherEventTypesAreIgnored() {
        listener.onMessage(envelope("branch.upserted", "{}"));

        verifyNoInteractions(projector);
    }

    @Test
    void roomUpsertedWithAMissingFieldIsDroppedWithoutCallingTheProjector() {
        listener.onMessage(envelope("room.upserted", """
                {"roomId":"%s","name":"Deluxe Double","quantity":4,"capacity":2,"sourceVersion":1}
                """.formatted(UUID.randomUUID())));

        verifyNoInteractions(projector);
    }

    @Test
    void aMissingBookableOrVersionIsNotReadAsFalseOrZero() {
        listener.onMessage(envelope("room.upserted", """
                {"roomId":"%s","providerId":"%s","branchId":"%s","name":"Deluxe Double","status":"ACTIVE",
                 "quantity":4,"capacity":2,"pricePerNight":{"amount":1200000,"currency":"VND"},
                 "timezone":"Asia/Ho_Chi_Minh"}
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())));

        verifyNoInteractions(projector);
    }

    @Test
    void unreadableMessageIsDroppedWithoutCallingTheProjector() {
        listener.onMessage("not json");

        verifyNoInteractions(projector);
    }

    private static String envelope(String type, String payload) {
        return """
                {"messageId":"m-1","correlationId":"c-1","type":"%s","timestamp":"2026-12-14T09:00:00Z","attempt":1,
                 "payload":%s}
                """.formatted(type, payload);
    }
}
