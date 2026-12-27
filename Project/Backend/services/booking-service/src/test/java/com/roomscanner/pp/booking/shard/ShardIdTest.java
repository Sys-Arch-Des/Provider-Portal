package com.roomscanner.pp.booking.shard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ShardIdTest {

    @Test
    void idsFromOneToTheShortMaximumAreAccepted() {
        assertThat(ShardId.of(1).value()).isEqualTo((short) 1);
        assertThat(ShardId.of(Short.MAX_VALUE).value()).isEqualTo(Short.MAX_VALUE);
    }

    @Test
    void zeroAndNegativeIdsAreRejected() {
        assertThatThrownBy(() -> ShardId.of(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ShardId.of(-3)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anIdThatDoesNotFitInAShortIsRejectedInsteadOfWrappingAround() {
        // 65537 would become shard 1 with a plain (short) cast.
        assertThatThrownBy(() -> ShardId.of(65537))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("65537");
        assertThatThrownBy(() -> ShardId.of(Short.MAX_VALUE + 1)).isInstanceOf(IllegalArgumentException.class);
    }
}
