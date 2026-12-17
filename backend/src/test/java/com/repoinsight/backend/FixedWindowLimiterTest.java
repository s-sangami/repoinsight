package com.repoinsight.backend;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class FixedWindowLimiterTest {

    @Test
    void zeroPerMinuteNeverBlocks() {
        FixedWindowLimiter limiter = new FixedWindowLimiter(0);
        for (int i = 0; i < 100; i++) {
            assertThatCode(() -> limiter.check("ip")).doesNotThrowAnyException();
        }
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
