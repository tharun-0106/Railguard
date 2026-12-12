package io.railguard.sim.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.sim.metrics.RunMetrics;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.world.Observation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The world's evaluation metrics agree with what an independent observer of the same run sees: every
 * intent counted once, every indeterminate attempt in response order, and the first time the router
 * learned each one's final outcome.
 */
class RunMetricsTest {

    @Test
    void metricsAgreeWithTheObservationStream() {
        List<Long> indeterminate = new ArrayList<>();
        Map<Long, Long> firstFinal = new HashMap<>();
        SimulationResult result = SimulationRunner.run(InjectedViolationTest.SCENARIO, InjectedViolationTest.SEED,
                (ids, rngs) -> new TestRouters.Compliant(ids), (Observation o) -> {
                    if (o.source() == Observation.Source.RESPONSE && !o.outcome().isFinal()) {
                        indeterminate.add(o.attemptId());
                    } else if (o.source() != Observation.Source.RESPONSE && o.outcome().isFinal()) {
                        firstFinal.putIfAbsent(o.attemptId(), o.timeMillis());
                    }
                });
        RunMetrics m = result.metrics();

        long intents = 0;
        long successes = 0;
        long gmv = 0;
        for (int minute = 0; minute < m.minutes(); minute++) {
            for (int method = 0; method < m.methods(); method++) {
                for (int bank = 0; bank < m.banks(); bank++) {
                    intents += m.intents(minute, method, bank);
                    successes += m.successes(minute, method, bank);
                    gmv += m.gmvPaise(minute, method, bank);
                }
            }
        }
        assertThat(intents).isEqualTo(result.intents());
        assertThat((double) successes / intents).isBetween(0.90, 0.97);
        assertThat(gmv).isPositive();
        assertThat(m.statusChecks()).isEqualTo(result.statusChecks()).isPositive();

        assertThat(m.indeterminateAttempts()).isEqualTo(indeterminate.size()).isPositive();
        int unknown = 0;
        for (int i = 0; i < m.indeterminateAttempts(); i++) {
            Long expected = firstFinal.get(indeterminate.get(i));
            if (expected == null) {
                assertThat(m.knownAt(i)).isEqualTo(RunMetrics.UNKNOWN);
                unknown++;
            } else {
                assertThat(m.knownAt(i)).isEqualTo(expected).isGreaterThan(m.createdAt(i));
                assertThat(m.knownAt(i)).isLessThanOrEqualTo(m.cutoffMillis());
            }
        }
        assertThat(unknown).as("some are never resolved within the run").isPositive();
        long calls = 0;
        for (int b = 0; b < m.banks(); b++) {
            calls += m.calls(b);
            assertThat(m.peakCallsPerSecond(b)).isGreaterThanOrEqualTo(0);
        }
        assertThat(calls).isEqualTo(result.statusChecks());
    }

    @Test
    void feesAreChargedPerAttemptAndCascadesAreCounted() {
        Map<String, Long> fees = new HashMap<>();
        InjectedViolationTest.SCENARIO.psps().forEach(p -> fees.put(p.id(), p.feePaise()));
        long[] expected = new long[3]; // attempts, fees, second attempts
        SimulationResult result = SimulationRunner.run(InjectedViolationTest.SCENARIO, InjectedViolationTest.SEED,
                (ids, rngs) -> new TestRouters.Compliant(ids) {
                    @Override
                    public io.railguard.core.routing.Decision route(io.railguard.core.payment.PaymentContext context,
                            long nowMillis) {
                        io.railguard.core.routing.Decision d = super.route(context, nowMillis);
                        expected[0]++;
                        expected[1] += fees.get(d.chosenPsp());
                        if (attemptsByIntent.get(context.intentId()) == 2) {
                            expected[2]++;
                        }
                        return d;
                    }
                }, io.railguard.sim.world.ObservationListener.NONE);
        RunMetrics m = result.metrics();
        assertThat(m.attempts()).isEqualTo(expected[0]).isEqualTo(result.attempts());
        assertThat(m.feesPaise()).isEqualTo(expected[1]);
        assertThat(m.cascadedIntents()).isEqualTo(expected[2]).isPositive();
        assertThat(m.attempts()).isEqualTo(result.intents() + m.cascadedIntents());
    }
}
