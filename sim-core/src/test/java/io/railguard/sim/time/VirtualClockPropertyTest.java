package io.railguard.sim.time;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;

class VirtualClockPropertyTest {

    @Property
    void advancesAreMonotonicAndSumUp(
            @ForAll @LongRange(min = 0, max = 4_000_000_000_000L) long start,
            @ForAll @Size(max = 200) List<@LongRange(min = 0, max = 86_400_000L) Long> deltas) {
        var clock = new VirtualClock(start);
        long expected = start;
        long previous = clock.nowMillis();

        for (long delta : deltas) {
            clock.advanceBy(delta);
            expected += delta;
            assertThat(clock.nowMillis()).isGreaterThanOrEqualTo(previous);
            previous = clock.nowMillis();
        }

        assertThat(clock.nowMillis()).isEqualTo(expected);
    }

    @Property
    void advanceToNeverMovesBackwards(
            @ForAll @LongRange(min = 0, max = 4_000_000_000_000L) long start,
            @ForAll @LongRange(min = -86_400_000L, max = 86_400_000L) long offset) {
        var clock = new VirtualClock(start);
        long target = start + offset;

        try {
            clock.advanceTo(target);
        } catch (IllegalArgumentException rejected) {
            assertThat(offset).isNegative();
        }

        assertThat(clock.nowMillis()).isGreaterThanOrEqualTo(start);
        assertThat(clock.nowMillis()).isEqualTo(offset < 0 ? start : target);
    }
}
