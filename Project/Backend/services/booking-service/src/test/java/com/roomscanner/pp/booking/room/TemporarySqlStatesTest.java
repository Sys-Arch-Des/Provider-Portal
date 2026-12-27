package com.roomscanner.pp.booking.room;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TemporarySqlStatesTest {

    @ParameterizedTest
    @ValueSource(strings = {"08006", "08001", "53100", "53200", "57P01", "57014", "25006", "40001", "40P01", "55P03"})
    void anUnavailableDatabaseIsTemporary(String state) {
        assertThat(TemporarySqlStates.isTemporary(new SQLException("x", state))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"42703", "42P01", "42601", "23505", "22001", "25001", "XX000", "0"})
    void aDeterministicErrorIsNotTemporary(String state) {
        assertThat(TemporarySqlStates.isTemporary(new SQLException("x", state))).isFalse();
    }

    @Test
    void noStateOrNoExceptionIsNotTemporary() {
        assertThat(TemporarySqlStates.isTemporary(new SQLException("x"))).isFalse();
        assertThat(TemporarySqlStates.isTemporary(null)).isFalse();
    }
}
