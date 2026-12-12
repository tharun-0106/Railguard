package io.railguard.ope.estimate;

import static io.railguard.ope.Logs.T0;
import static io.railguard.ope.Logs.TECH;
import static io.railguard.ope.Logs.answered;
import static io.railguard.ope.Logs.pending;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.routing.ActionProbabilities;
import io.railguard.ope.censoring.CensoringWeights;
import io.railguard.ope.log.LogRecord;
import io.railguard.ope.log.LogSnapshot;
import io.railguard.ope.log.LoggedRow;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every estimator × treatment on a four-row log whose values are worked out by hand:
 *
 * <pre>
 * row  chose  μ    π(chosen)  w    snapshot shows
 * 1    a      0.5  0.25       0.5  success (final response, G = 1)
 * 2    a      0.5  0.25       0.5  technical decline (final, G = 1)
 * 3    b      0.5  0.75       1.5  pending, learned success before T (G = 0.5)
 * 4    b      0.5  0.75       1.5  pending at cutoff (q = 0.4)
 * </pre>
 *
 * All rows share one context, so the outcome model's prediction for a PSP is its mean shrunk three
 * times (bank → method → PSP → window mean) with strength 10.
 */
class EstimatorsTest {

    static final long T = T0 + 3_600_000;
    static final ActionProbabilities QUARTER_A = (ctx, candidates) -> {
        double[] p = new double[candidates.size()];
        for (int i = 0; i < p.length; i++) {
            p[i] = candidates.get(i).equals("psp-a") ? 0.25 : 0.75;
        }
        return p;
    };
    static final CensoringWeights FIXED = new CensoringWeights() {
        @Override
        public double observeProbability(LoggedRow row) {
            return row.record().response().indeterminate() ? 0.5 : 1.0;
        }

        @Override
        public double eventualSuccess(LoggedRow row) {
            return 0.4;
        }
    };

    static List<LoggedRow> rows() {
        List<LogRecord> log = List.of(
                answered(1, "psp-a", 0.5, T0, Outcome.SUCCESS),
                answered(2, "psp-a", 0.5, T0, TECH),
                pending(3, "psp-b", 0.5, T0, T0 + 60_000, Outcome.SUCCESS),
                pending(4, "psp-b", 0.5, T0, T + 1, TECH));
        return LogSnapshot.cut(log, T);
    }

    /** m̂ for a PSP with outcome sum s over n rows, window mean g: three nested shrinks. */
    static double m(double s, double n, double g) {
        double p = (s + 10 * g) / (n + 10);
        double pm = (s + 10 * p) / (n + 10);
        return (s + 10 * pm) / (n + 10);
    }

    static Stream<Arguments> expected() {
        // DROP: rows 1-3; a: {1, 0}, b: {1}; window mean 2/3.
        double gD = 2.0 / 3;
        double aD = m(1, 2, gD);
        double bD = m(1, 1, gD);
        double dmD = 0.25 * aD + 0.75 * bD;
        double drD = dmD + (0.5 * (1 - aD) + 0.5 * (0 - aD) + 1.5 * (1 - bD)) / 3;
        // AS_FAILURE: a: {1, 0}, b: {1, 0}; window mean 1/2.
        double aF = m(1, 2, 0.5);
        double bF = m(1, 2, 0.5);
        double dmF = 0.25 * aF + 0.75 * bF;
        double drF = dmF + (0.5 * (1 - aF) + 0.5 * (0 - aF) + 1.5 * (1 - bF) + 1.5 * (0 - bF)) / 4;
        // AWARE: a: {1, 0}, b: {1, 0.4}; window mean 2.4/4.
        double gW = 2.4 / 4;
        double aW = m(1, 2, gW);
        double bW = m(1.4, 2, gW);
        double dmW = 0.25 * aW + 0.75 * bW;
        double drW = dmW + (0.5 * (1 - aW) + 0.5 * (0 - aW) + 1.5 * (1 - bW) / 0.5) / 4;
        return Stream.of(
                Arguments.of("dm-drop", dmD),
                Arguments.of("dm-as-failure", dmF),
                Arguments.of("dm-aware", dmW),
                Arguments.of("ips-drop", (0.5 + 1.5) / 3),
                Arguments.of("ips-as-failure", (0.5 + 1.5) / 4),
                Arguments.of("ips-aware", (0.5 + 1.5 / 0.5) / 4),
                Arguments.of("snips-drop", (0.5 + 1.5) / (0.5 + 0.5 + 1.5)),
                Arguments.of("snips-as-failure", (0.5 + 1.5) / 4.0),
                Arguments.of("snips-aware", (0.5 + 1.5 / 0.5) / (0.5 + 0.5 + 1.5 / 0.5)),
                Arguments.of("dr-drop", drD),
                Arguments.of("dr-as-failure", drF),
                Arguments.of("dr-aware", drW));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("expected")
    void matchesTheHandWorkedValue(String name, double value) {
        EvaluationSet data = EvaluationSet.of(rows(), TargetPolicy.of("quarter-a", QUARTER_A), FIXED);
        OffPolicyEstimator e = Estimators.grid().stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow();

        assertThat(e.estimate(data)).isCloseTo(value, within(1e-12));
    }

    @Test
    void theGridHasTwelveDistinctEstimators() {
        assertThat(Estimators.grid()).extracting(OffPolicyEstimator::name).doesNotHaveDuplicates().hasSize(12)
                .startsWith("dm-drop", "dm-as-failure", "dm-aware", "ips-drop");
    }

    @Test
    void withoutCensoringEveryTreatmentAgrees() {
        List<LogRecord> log = List.of(
                answered(1, "psp-a", 0.5, T0, Outcome.SUCCESS),
                answered(2, "psp-a", 0.25, T0, TECH),
                answered(3, "psp-b", 0.5, T0, Outcome.SUCCESS),
                pending(4, "psp-b", 0.8, T0, T0 + 5_000, TECH));
        EvaluationSet data = EvaluationSet.of(LogSnapshot.cut(log, T), TargetPolicy.of("q", QUARTER_A), ALWAYS_SEEN);

        for (String family : List.of("dm", "ips", "snips", "dr")) {
            Map<String, Double> v = new java.util.TreeMap<>();
            for (OffPolicyEstimator e : Estimators.grid()) {
                if (e.name().startsWith(family + "-")) {
                    v.put(e.name(), e.estimate(data));
                }
            }
            assertThat(v.values().stream().distinct().count()).as(family + " " + v).isEqualTo(1);
        }
    }

    @Test
    void onPolicyIpsSnipsAndDrAreTheSampleMean() {
        EvaluationSet data = EvaluationSet.of(rows(), TargetPolicy.onPolicy("ts"), FIXED);

        // DROP: rows 1-3, two successes; AS_FAILURE: four rows, two successes.
        for (String name : List.of("ips-drop", "snips-drop", "dr-drop")) {
            assertThat(estimate(name, data)).as(name).isCloseTo(2.0 / 3, within(1e-12));
        }
        for (String name : List.of("ips-as-failure", "snips-as-failure", "dr-as-failure")) {
            assertThat(estimate(name, data)).as(name).isCloseTo(0.5, within(1e-12));
        }
        assertThat(data.pendingShare()).isEqualTo(0.25);
    }

    @Test
    void anEmptyWindowHasNoEstimate() {
        EvaluationSet data = EvaluationSet.of(List.of(), TargetPolicy.onPolicy("ts"), FIXED);

        assertThat(Estimators.grid()).allSatisfy(e -> assertThat(e.estimate(data)).isNaN());
    }

    static final CensoringWeights ALWAYS_SEEN = new CensoringWeights() {
        @Override
        public double observeProbability(LoggedRow row) {
            return 1.0;
        }

        @Override
        public double eventualSuccess(LoggedRow row) {
            throw new AssertionError("no row is pending");
        }
    };

    static double estimate(String name, EvaluationSet data) {
        return Estimators.grid().stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow()
                .estimate(data);
    }
}
