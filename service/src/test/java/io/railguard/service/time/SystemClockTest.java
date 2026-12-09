package io.railguard.service.time;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SystemClockTest {

    @Test
    void followsSystemTime() {
        var clock = new SystemClock();

        long before = System.currentTimeMillis();
        long now = clock.nowMillis();
        long after = System.currentTimeMillis();

        assertThat(now).isBetween(before, after);
        assertThat(clock.now().toEpochMilli()).isGreaterThanOrEqualTo(now);
    }
}
