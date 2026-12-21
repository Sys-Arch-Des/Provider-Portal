package com.roomscanner.pp.booking.quote;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QuoteRequestTest {
    private static final LocalDate IN = LocalDate.of(2027, 1, 10);
    private static final String ROOM = UUID.randomUUID().toString();

    private static QuoteRequest ok(String id, int quantity, int adults, int children, LocalDate out) {
        return new QuoteRequest(id, "c-9", "platform-14", ROOM, IN, out, quantity, adults, children);
    }

    @Test
    void aValidRequestIsAccepted() {
        assertThat(ok("qr-1", 1, 1, 0, IN.plusDays(1)).quantity()).isOne();
    }

    @Test
    void zeroRoomsAreRefused() {
        assertThatThrownBy(() -> ok("qr-1", 0, 1, 0, IN.plusDays(1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void noAdultsOrNegativeChildrenAreRefused() {
        assertThatThrownBy(() -> ok("qr-1", 1, 0, 1, IN.plusDays(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ok("qr-1", 1, 1, -1, IN.plusDays(1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aStayMustEndAfterItStarts() {
        assertThatThrownBy(() -> ok("qr-1", 1, 1, 0, IN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ok("qr-1", 1, 1, 0, IN.minusDays(1))).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "has\0nul"})
    void blankOrNulIdsAreRefused(String id) {
        assertThatThrownBy(() -> ok(id, 1, 1, 0, IN.plusDays(1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anIdOverTheColumnLimitIsRefused() {
        assertThatThrownBy(() -> ok("x".repeat(129), 1, 1, 0, IN.plusDays(1))).isInstanceOf(IllegalArgumentException.class);
        assertThat(ok("x".repeat(128), 1, 1, 0, IN.plusDays(1))).isNotNull();
    }

    @Test
    void onlyACanonicalRoomIdMatchesTheLocator() {
        assertThat(ok("qr-1", 1, 1, 0, IN.plusDays(1)).locatorId()).isEqualTo(UUID.fromString(ROOM));
        var upper = new QuoteRequest("qr-1", "c-9", "platform-14", ROOM.toUpperCase(), IN, IN.plusDays(1), 1, 1, 0);
        assertThat(upper.locatorId()).isNull();
        var text = new QuoteRequest("qr-1", "c-9", "platform-14", "not-a-uuid", IN, IN.plusDays(1), 1, 1, 0);
        assertThat(text.locatorId()).isNull();
    }

    @Test
    void aStayOfThirtyNightsIsAcceptedAndThirtyOneIsRefused() {
        assertThat(ok("qr-1", 1, 1, 0, IN.plusDays(QuoteRequest.MAX_NIGHTS)).checkOut()).isEqualTo(IN.plusDays(30));
        assertThatThrownBy(() -> ok("qr-1", 1, 1, 0, IN.plusDays(31))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ok("qr-1", 1, 1, 0, IN.plusYears(5))).isInstanceOf(IllegalArgumentException.class);
    }
}
