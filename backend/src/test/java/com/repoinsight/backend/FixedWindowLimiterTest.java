package com.repoinsight.backend;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class FixedWindowLimiterTest {

    @Test
    void zeroPerMinuteIsRejected() {
        assertThatThrownBy(() -> new FixedWindowLimiter(0)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 1");
    }

    @Test
    void aNegativeLimitIsRejectedAndTheMessageNamesTheSetting() {
        assertThatThrownBy(() -> new FixedWindowLimiter(-1, "app.chat.requests-per-minute"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("app.chat.requests-per-minute must be at least 1 request per minute, but is -1");
    }

    @Test
    void positivePerMinuteBlocksAfterLimit() {
        FixedWindowLimiter limiter = new FixedWindowLimiter(3);
        for (int i = 0; i < 3; i++) {
            assertThatCode(() -> limiter.check("ip")).doesNotThrowAnyException();
        }
        assertThatThrownBy(() -> limiter.check("ip")).isInstanceOf(RequestRateLimitedException.class);
    }
}
