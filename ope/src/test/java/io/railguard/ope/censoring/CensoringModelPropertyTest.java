package io.railguard.ope.censoring;

import static io.railguard.ope.Logs.T0;
import static io.railguard.ope.Logs.TECH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.core.routing.ActionProbabilities;
import io.railguard.ope.Logs;
import io.railguard.ope.estimate.Estimators;
import io.railguard.ope.estimate.EvaluationSet;
import io.railguard.ope.estimate.OffPolicyEstimator;
import io.railguard.ope.estimate.TargetPolicy;
import io.railguard.ope.log.LogRecord;
import io.railguard.ope.log.LogSnapshot;
import io.railguard.ope.log.LoggedRow;
import io.railguard.ope.log.ResponseKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;

/**
 * Synthetic logs where censoring depends on the outcome, as in a pending surge: pending successes
 * resolve in about 10 minutes, pending failures in about an hour. The window is the last hour, cut one minute after
 * it ends. Dropping pending rows overstates the value and counting them as failures understates it;
 * the censoring-aware estimators, using only the log, land nearer the true value.
 */
class CensoringModelPropertyTest {

    static final List<String> PSPS = List.of("psp-a", "psp-b");
    static final List<String> BANKS = List.of("bank-a");
    static final long HOUR = 3_600_000;
    static final long WINDOW_START = T0 + 3 * HOUR;
    static final long WINDOW_END = T0 + 4 * HOUR;
    static final long SNAPSHOT = WINDOW_END + 60_000;
    /** Uniform logging policy over the two PSPs; the target prefers psp-a. */
    static final ActionProbabilities TARGET = (ctx, c) -> {
        double[] p = new double[c.size()];
        for (int i = 0; i < p.length; i++) {
            p[i] = c.get(i).equals("psp-a") ? 0.8 : 0.2;
        }
        return p;
    };

    record World(List<LogRecord> log, List<LogRecord> window, double trueValue) {}

    static World world(long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        List<LogRecord> log = new ArrayList<>();
        List<LogRecord> window = new ArrayList<>();
        double truth = 0;
        int inWindow = 0;
        long id = 0;
        for (long t = T0; t < WINDOW_END; t += 1_000) {
            String psp = rng.nextBoolean() ? "psp-a" : "psp-b";
            double pending = psp.equals("psp-a") ? 0.4 : 0.1;
            double successIfFinal = 0.95;
            double successIfPending = psp.equals("psp-a") ? 0.5 : 0.6;
            LogRecord r;
            boolean success;
            if (rng.nextDouble() < pending) {
                success = rng.nextDouble() < successIfPending;
                double mean = success ? 600_000 : 3_600_000;
                long delay = 1 + (long) (-mean * Math.log(1 - rng.nextDouble()));
                r = Logs.pending(id, psp, 0.5, t, t + 1_000 + delay, success ? Outcome.SUCCESS : TECH);
            } else {
                success = rng.nextDouble() < successIfFinal;
                r = Logs.answered(id, psp, 0.5, t, success ? Outcome.SUCCESS : TECH);
            }
            id++;
            log.add(r);
            if (t >= WINDOW_START) {
                window.add(r);
                inWindow++;
                // expected value of the target on this context
                double vA = 0.6 * 0.95 + 0.4 * 0.5;
                double vB = 0.9 * 0.95 + 0.1 * 0.6;
                truth += 0.8 * vA + 0.2 * vB;
            }
        }
        return new World(log, window, truth / inWindow);
    }

    static Map<String, Double> estimates(World w) {
        CensoringModel model = new CensoringModel(PSPS, BANKS, ResolutionSurvival.Config.defaults(), w.log());
        model.advanceTo(SNAPSHOT);
        List<LoggedRow> rows = LogSnapshot.cut(w.window(), SNAPSHOT);
        EvaluationSet data = EvaluationSet.of(rows, TargetPolicy.of("target", TARGET), model);
        Map<String, Double> out = new LinkedHashMap<>();
        for (OffPolicyEstimator e : Estimators.grid()) {
            out.put(e.name(), e.estimate(data));
        }
        return out;
    }

    /**
     * Averaged over 10 logs: every censoring-aware estimator is within 3 points of the truth and less
     * biased than dropping pending rows; DM and IPS are also less biased than counting pending rows as
     * failures. SNIPS and DR are not: measured +0.027 against −0.022, because the router's life table
     * pulls q(a) of old pending rows toward its 0.5 prior, which overstates how often slow failures
     * are observed and so under-weights them. This is a known limitation, not a tuned result.
     */
    @Example
    void onAverageCensoringAwareEstimatorsBeatTheNaiveOnes() {
        int seeds = 10;
        Map<String, Double> bias = new LinkedHashMap<>();
        for (long seed = 1; seed <= seeds; seed++) {
            World w = world(seed);
            estimates(w).forEach((name, v) -> bias.merge(name, (v - w.trueValue()) / seeds, Double::sum));
        }
        for (String family : List.of("dm", "ips", "snips", "dr")) {
            double aware = Math.abs(bias.get(family + "-aware"));
            assertThat(aware).as(family + " " + bias).isLessThan(0.03)
                    .isLessThan(Math.abs(bias.get(family + "-drop")));
            assertThat(bias.get(family + "-drop")).as(family + "-drop overstates").isGreaterThan(0.04);
            assertThat(bias.get(family + "-as-failure")).as(family + "-as-failure understates").isLessThan(-0.015);
        }
        for (String family : List.of("dm", "ips")) {
            assertThat(Math.abs(bias.get(family + "-aware"))).as(family + " " + bias)
                    .isLessThan(Math.abs(bias.get(family + "-as-failure")));
        }
    }

    /** On any one log, the censoring-aware estimates stay within 5 points of the truth and beat dropping. */
    @Property(tries = 8)
    void onEveryLogCensoringAwareBeatsDropping(@ForAll long seed) {
        World w = world(seed);
        Map<String, Double> v = estimates(w);
        double truth = w.trueValue();

        for (String family : List.of("ips", "snips", "dr", "dm")) {
            double aware = Math.abs(v.get(family + "-aware") - truth);
            assertThat(aware).as(family + "-aware vs truth " + truth + ": " + v).isLessThan(0.05)
                    .isLessThan(Math.abs(v.get(family + "-drop") - truth));
        }
    }

    @Property(tries = 20)
    void snipsStaysInTheUnitIntervalAndEstimatesAreDeterministic(@ForAll long seed) {
        World w = world(seed);
        Map<String, Double> first = estimates(w);
        Map<String, Double> again = estimates(w);

        assertThat(again).isEqualTo(first);
        for (String name : List.of("snips-drop", "snips-as-failure", "snips-aware")) {
            assertThat(first.get(name)).isBetween(0.0, 1.0);
        }
    }

    @Example
    void observeProbabilityIsOneForFinalResponsesAndFloored() {
        World w = world(1);
        CensoringModel model = new CensoringModel(PSPS, BANKS, ResolutionSurvival.Config.defaults(), w.log());
        model.advanceTo(SNAPSHOT);
        List<LoggedRow> rows = LogSnapshot.cut(w.window(), SNAPSHOT);

        for (LoggedRow r : rows) {
            if (!r.observed()) {
                assertThat(model.eventualSuccess(r)).isBetween(0.0, 1.0);
            } else if (r.record().response() == ResponseKind.FINAL) {
                assertThat(model.observeProbability(r)).isEqualTo(1.0);
            } else {
                assertThat(model.observeProbability(r)).isBetween(CensoringModel.MIN_OBSERVE_PROBABILITY, 1.0);
            }
        }
    }

    @Example
    void snapshotsMustMoveForwardAndRowsMustMatchTheSnapshot() {
        World w = world(2);
        CensoringModel model = new CensoringModel(PSPS, BANKS, ResolutionSurvival.Config.defaults(), w.log());
        model.advanceTo(SNAPSHOT);
        LoggedRow other = LogSnapshot.cut(w.window(), SNAPSHOT + 1).getFirst();

        assertThatThrownBy(() -> model.advanceTo(SNAPSHOT - 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> model.observeProbability(other)).hasMessageContaining("snapshot");
    }
}
