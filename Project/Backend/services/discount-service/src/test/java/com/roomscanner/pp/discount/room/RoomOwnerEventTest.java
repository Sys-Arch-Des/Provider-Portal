package com.roomscanner.pp.discount.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** #201 review: only ACTIVE is a live room; every other status means archived, as for Search. */
class RoomOwnerEventTest {

    @ParameterizedTest
    @ValueSource(strings = {"ARCHIVED", "INACTIVE", "DRAFT", "active", ""})
    void anyStatusOtherThanActiveIsArchived(String status) {
        assertThat(event(status).active()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE"})
    void onlyActiveIsLive(String status) {
        assertThat(event(status).active()).isTrue();
    }

    private static RoomOwnerEvent event(String status) {
        return new RoomOwnerEvent(UUID.randomUUID(), UUID.randomUUID(), 1L, status);
    }
}
