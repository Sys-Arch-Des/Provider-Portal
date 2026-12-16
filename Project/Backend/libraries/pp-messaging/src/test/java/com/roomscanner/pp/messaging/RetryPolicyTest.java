package com.roomscanner.pp.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    @Test
    void defaultIsOneSendPlusThreeResendsWithFiveSecondTimeout() {
        assertThat(RetryPolicy.DEFAULT.maxResends()).isEqualTo(3);
        assertThat(RetryPolicy.DEFAULT.replyTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(RetryPolicy.DEFAULT.maxAttempts()).isEqualTo(4);
    }

    @Test
    void resendIsAllowedUntilTheLastResendIsUsed() {
        assertThat(RetryPolicy.DEFAULT.canResend(1)).isTrue();
        assertThat(RetryPolicy.DEFAULT.canResend(3)).isTrue();
        assertThat(RetryPolicy.DEFAULT.canResend(4)).isFalse();
    }

    @Test
    void zeroResendsMeansASingleAttempt() {
        RetryPolicy singleAttempt = new RetryPolicy(0, Duration.ofSeconds(1));

        assertThat(singleAttempt.maxAttempts()).isEqualTo(1);
        assertThat(singleAttempt.canResend(1)).isFalse();
    }

    @Test
    void rejectsNegativeResends() {
        assertThatThrownBy(() -> new RetryPolicy(-1, Duration.ofSeconds(5)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsMissingZeroOrNegativeTimeout() {
        assertThatThrownBy(() -> new RetryPolicy(3, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new RetryPolicy(3, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetryPolicy(3, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
