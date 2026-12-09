package io.railguard.sim.time;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class VirtualClockTest {

    private static final long START = Instant.parse("2025-03-26T10:00:00Z").toEpochMilli();

    @Test
    void startsAtGivenTime() {
        var clock = new VirtualClock(START);

        assertThat(clock.nowMillis()).isEqualTo(START);
        assertThat(clock.now()).isEqualTo(Instant.ofEpochMilli(START));
    }

    @ParameterizedTest(name = "advanceBy({0}) -> start + {0}")
    @CsvSource({"0", "1", "90000", "7200000"})
    void advanceByMovesForward(long delta) {
        var clock = new VirtualClock(START);

        clock.advanceBy(delta);

        assertThat(clock.nowMillis()).isEqualTo(START + delta);
    }

    @ParameterizedTest(name = "advanceTo(start + {0})")
    @CsvSource({"0", "1", "90000"})
    void advanceToMovesToTarget(long offset) {
        var clock = new VirtualClock(START);

        clock.advanceTo(START + offset);

        assertThat(clock.nowMillis()).isEqualTo(START + offset);
    }

    @ParameterizedTest(name = "advanceTo(now - {0}) is rejected")
    @CsvSource({"1", "90000"})
    void advanceToRejectsGoingBackwards(long back) {
        var clock = new VirtualClock(START);

        assertThatThrownBy(() -> clock.advanceTo(START - back))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("backwards");
        assertThat(clock.nowMillis()).isEqualTo(START);
    }

    @ParameterizedTest(name = "advanceBy({0}) is rejected")
    @CsvSource({"-1", "-90000"})
    void advanceByRejectsNegativeDelta(long delta) {
        var clock = new VirtualClock(START);

        assertThatThrownBy(() -> clock.advanceBy(delta)).isInstanceOf(IllegalArgumentException.class);
        assertThat(clock.nowMillis()).isEqualTo(START);
    }

    @Test
    void advanceByRejectsOverflow() {
        var clock = new VirtualClock(Long.MAX_VALUE - 1);

        assertThatThrownBy(() -> clock.advanceBy(2)).isInstanceOf(ArithmeticException.class);
        assertThat(clock.nowMillis()).isEqualTo(Long.MAX_VALUE - 1);
    }
}
