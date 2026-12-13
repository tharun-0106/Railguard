package io.railguard.loadtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.loadtest.LatencyRecorder.Endpoint;
import io.railguard.loadtest.LatencyRecorder.Stats;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LatencyRecorderTest {

    @Test
    void percentilesAndErrorsPerCell() {
        LatencyRecorder r = new LatencyRecorder(2);
        for (int ms = 1; ms <= 1000; ms++) {
            r.record(1, 1, Endpoint.ROUTE, ms * 1000L, ms % 100 != 0);
        }
        Stats s = r.stats(1, Endpoint.ROUTE);
        assertThat(s.count()).isEqualTo(1000);
        assertThat(s.errors()).isEqualTo(10);
        assertThat((double) s.p50()).isCloseTo(500_000, within(500.0));
        assertThat((double) s.p99()).isCloseTo(990_000, within(1_000.0));
        assertThat((double) s.p999()).isCloseTo(999_000, within(1_000.0));
        assertThat((double) s.max()).isCloseTo(1_000_000, within(1_000.0));
        assertThat(r.stats(0, Endpoint.ROUTE)).isEqualTo(Stats.EMPTY);
        assertThat(r.stats(1, Endpoint.OUTCOME)).isEqualTo(Stats.EMPTY);
    }

    @Test
    void warmUpIsKeptApart() {
        LatencyRecorder r = new LatencyRecorder(1);
        r.record(LoadProfile.WARM_UP, 0, Endpoint.ROUTE, 5_000, true);
        r.record(0, 0, Endpoint.WEBHOOK, 2_000, false);
        assertThat(r.stats(LoadProfile.WARM_UP, Endpoint.ROUTE).count()).isEqualTo(1);
        assertThat(r.stats(0, Endpoint.ROUTE).count()).isZero();
        assertThat(r.total(0)).isEqualTo(new Stats(1, 1, 0, 0, 0, 0));
    }

    @Test
    void completionsCountWhereTheyFinishAndOnlyWhenOk() {
        LatencyRecorder r = new LatencyRecorder(2);
        r.record(0, 0, Endpoint.ROUTE, 5_000, true);
        r.record(0, LoadProfile.WARM_UP, Endpoint.ROUTE, 9_000_000, true); // started in hold 0, finished in the gap
        r.record(LoadProfile.WARM_UP, 1, Endpoint.ROUTE, 3_000_000, true); // started in the ramp, finished in hold 1
        r.record(1, 1, Endpoint.ROUTE, 10_000_000, false);
        assertThat(r.completedOk(0, Endpoint.ROUTE)).isEqualTo(1);
        assertThat(r.completedOk(1, Endpoint.ROUTE)).isEqualTo(1);
        assertThat(r.completedOk(LoadProfile.WARM_UP, Endpoint.ROUTE)).isEqualTo(1);
        assertThat(r.stats(0, Endpoint.ROUTE).count()).isEqualTo(2);
        assertThat(r.completedOk(0, Endpoint.OUTCOME)).isZero();
    }

    @Test
    void outOfRangeValuesAreClamped() {
        LatencyRecorder r = new LatencyRecorder(1);
        r.record(0, 0, Endpoint.ROUTE, -3, true);
        r.record(0, 0, Endpoint.ROUTE, Long.MAX_VALUE, false);
        assertThat(r.stats(0, Endpoint.ROUTE).count()).isEqualTo(2);
    }

    @Test
    void concurrentRecordingLosesNothing() throws InterruptedException {
        LatencyRecorder r = new LatencyRecorder(1);
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            threads.add(Thread.ofPlatform().start(() -> {
                for (int i = 0; i < 10_000; i++) {
                    r.record(0, 0, Endpoint.OUTCOME, 1_000 + i, i % 1000 != 0);
                }
            }));
        }
        for (Thread t : threads) {
            t.join();
        }
        assertThat(r.stats(0, Endpoint.OUTCOME).count()).isEqualTo(80_000);
        assertThat(r.stats(0, Endpoint.OUTCOME).errors()).isEqualTo(80);
    }
}
