package io.railguard.core.routing;

import static io.railguard.core.routing.BaselinePoliciesTest.PSPS;
import static io.railguard.core.routing.BaselinePoliciesTest.T0;
import static io.railguard.core.routing.BaselinePoliciesTest.ctx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.SplittableRandom;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;

/**
 * A stationary policy's action distribution is a probability vector over the candidates, matches the
 * propensity {@code route} logs for the PSP it picks, and matches how often {@code route} picks each
 * PSP. Reading it draws no random numbers, so it never changes later decisions.
 */
class ActionProbabilitiesPropertyTest {

    static final PaymentContext CTX = ctx(1, PaymentMethod.UPI_INTENT, "bank-a");

    /** A non-empty random subset of the PSPs, in a random order. */
    static List<String> candidates(long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        List<String> pool = new ArrayList<>(PSPS);
        List<String> out = new ArrayList<>();
        int n = 1 + rng.nextInt(pool.size());
        for (int i = 0; i < n; i++) {
            out.add(pool.remove(rng.nextInt(pool.size())));
        }
        return out;
    }

    static double[] weights(long seed) {
        SplittableRandom rng = new SplittableRandom(~seed);
        double[] w = new double[PSPS.size()];
        for (int i = 0; i < w.length; i++) {
            w[i] = 0.05 + rng.nextDouble() * 10;
        }
        return w;
    }

    @Property(tries = 500)
    void staticIsOneHotOnTheRoutedPsp(@ForAll long seed) {
        StaticPriority policy = new StaticPriority(PSPS);
        List<String> c = candidates(seed);

        double[] p = policy.probabilities(CTX, c);
        Decision d = policy.route(CTX, T0, new HashSet<>(c));

        assertThat(p).hasSize(c.size());
        assertThat(sum(p)).isCloseTo(1.0, within(1e-12));
        assertThat(p[c.indexOf(d.chosenPsp())]).isEqualTo(1.0);
        assertThat(p[c.indexOf(d.chosenPsp())]).isEqualTo(d.propensity());
    }

    @Property(tries = 500)
    void wrrMatchesTheLoggedPropensity(@ForAll long seed) {
        double[] w = weights(seed);
        WeightedRoundRobin policy = new WeightedRoundRobin(PSPS, w, new SplittableRandom(seed));
        List<String> c = candidates(seed);

        double[] p = policy.probabilities(CTX, c);
        assertThat(p).hasSize(c.size());
        assertThat(sum(p)).isCloseTo(1.0, within(1e-12));
        for (int i = 0; i < 20; i++) {
            Decision d = policy.route(CTX, T0 + i, new HashSet<>(c));
            assertThat(p[c.indexOf(d.chosenPsp())]).isCloseTo(d.propensity(), within(1e-12));
        }
    }

    @Property(tries = 50)
    void wrrMatchesTheEmpiricalSplit(@ForAll long seed, @ForAll @IntRange(min = 0, max = 3) int drop) {
        double[] w = weights(seed);
        WeightedRoundRobin policy = new WeightedRoundRobin(PSPS, w, new SplittableRandom(seed));
        List<String> c = new ArrayList<>(PSPS);
        c.remove(drop);
        double[] p = policy.probabilities(CTX, c);

        int n = 20_000;
        int[] hits = new int[c.size()];
        for (int i = 0; i < n; i++) {
            hits[c.indexOf(policy.route(CTX, T0, new HashSet<>(c)).chosenPsp())]++;
        }
        for (int i = 0; i < c.size(); i++) {
            double se = Math.sqrt(p[i] * (1 - p[i]) / n);
            assertThat((double) hits[i] / n).isCloseTo(p[i], within(5 * se + 1e-9));
        }
    }

    @Property(tries = 200)
    void readingProbabilitiesDoesNotChangeDecisions(@ForAll long seed) {
        double[] w = weights(seed);
        WeightedRoundRobin plain = new WeightedRoundRobin(PSPS, w, new SplittableRandom(seed));
        WeightedRoundRobin read = new WeightedRoundRobin(PSPS, w, new SplittableRandom(seed));
        for (int i = 0; i < 50; i++) {
            read.probabilities(CTX, candidates(seed + i));
            assertThat(read.route(CTX, T0 + i)).isEqualTo(plain.route(CTX, T0 + i));
        }
    }

    @Example
    void unknownPspsGetZeroAndAllUnknownIsRejected() {
        StaticPriority s = new StaticPriority(PSPS);
        WeightedRoundRobin w = new WeightedRoundRobin(PSPS, new double[] {1, 1, 1, 1}, new SplittableRandom(1));

        assertThat(s.probabilities(CTX, List.of("psp-z", "psp-c", "psp-b"))).containsExactly(0, 0, 1);
        assertThat(w.probabilities(CTX, List.of("psp-z", "psp-a"))).containsExactly(0, 1);
        assertThatThrownBy(() -> s.probabilities(CTX, List.of("psp-z"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> w.probabilities(CTX, List.of("psp-z"))).isInstanceOf(IllegalArgumentException.class);
    }

    static double sum(double[] p) {
        double s = 0;
        for (double v : p) {
            s += v;
        }
        return s;
    }
}
