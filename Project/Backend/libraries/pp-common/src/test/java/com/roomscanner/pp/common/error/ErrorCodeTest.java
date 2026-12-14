package com.roomscanner.pp.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ErrorCodeTest {

    @Test
    void onlyTemporarilyUnavailableIsRetryable() {
        for (ErrorCode code : ErrorCode.values()) {
            assertThat(code.retryable()).as(code.name()).isEqualTo(code == ErrorCode.TEMPORARILY_UNAVAILABLE);
        }
    }
}
