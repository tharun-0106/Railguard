package io.railguard.experiments.ope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.experiments.Policies;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.ObservationListener;
import java.util.List;
import org.junit.jupiter.api.Test;

class WindowsTest {

    static final long HOUR = Windows.HOUR;

    @Test
    void pendingSurgeHasItsIncidentAndTheQuietHoursAroundIt() {
        Scenario s = DecisionLogTest.holdout("pending_surge", 10_000);
        List<Windows.Window> windows = Windows.of(s, OpeRun.maxCutoffMillis());

        // incident 18:30-19:45; hours 18, 19 and 20 (within 30 min of its end) are not normal; hour 23
        // ends less than 1 h before arrivals stop
        assertThat(windows.getFirst().kind()).isEqualTo(Windows.Kind.INCIDENT);
        assertThat(windows.getFirst().endMillis() - windows.getFirst().startMillis()).isEqualTo(75 * 60_000L);
        assertThat(windows.stream().filter(w -> w.kind() == Windows.Kind.NORMAL)
                .map(w -> (w.startMillis() - s.startMillis()) / HOUR).toList())
                .containsExactly(0L, 1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L, 13L, 14L, 15L, 16L, 17L, 21L,
                        22L);
    }

    @Test
    void anIncidentWindowCoversItsMethodsAndBanksByArrivalMinute() {
        Scenario s = DecisionLogTest.holdout("pending_surge", 10_000);
        Windows.Window w = Windows.of(s, OpeRun.maxCutoffMillis()).getFirst();
        long start = s.startMillis();

        assertThat(w.covers(start, w.startMillis(), PaymentMethod.UPI_INTENT, "bank-c")).isTrue();
        assertThat(w.covers(start, w.startMillis() + 59_999, PaymentMethod.UPI_COLLECT, "bank-c")).isTrue();
        assertThat(w.covers(start, w.startMillis() - 1, PaymentMethod.UPI_INTENT, "bank-c")).isFalse();
        assertThat(w.covers(start, w.endMillis(), PaymentMethod.UPI_INTENT, "bank-c")).isFalse();
        assertThat(w.covers(start, w.startMillis(), PaymentMethod.CARD, "bank-c")).isFalse();
    }

    @Test
    void theIncidentWindowValueIsTheRunsIncidentWindowSuccessRate() {
        Scenario s = DecisionLogTest.holdout("pending_surge", 20_000);
        SimulationResult r = SimulationRunner.run(s, 2, Policies.factory(Policies.parse("wrr+schedule"),
                Policies.RouterSetup.of(s), DecisionLogTest.DETECTORS, 0.05, x -> {}), ObservationListener.NONE);
        Windows.Window w = Windows.of(s, OpeRun.maxCutoffMillis()).getFirst();

        long intents = 0;
        long successes = 0;
        var m = r.metrics();
        for (int minute = 0; minute < m.minutes(); minute++) {
            long t = m.startMillis() + minute * 60_000L;
            if (t < w.startMillis() || t >= w.endMillis()) {
                continue;
            }
            for (int k = 0; k < m.methods(); k++) {
                if (!w.incident().methods().contains(s.methods().get(k).method())) {
                    continue;
                }
                for (int b = 0; b < m.banks(); b++) {
                    intents += m.intents(minute, k, b);
                    successes += m.successes(minute, k, b);
                }
            }
        }
        assertThat(w.value(s, m)).isCloseTo((double) successes / intents, within(1e-12));
    }
}
