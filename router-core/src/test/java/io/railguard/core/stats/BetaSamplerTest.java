package io.railguard.core.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.SplittableRandom;
import org.apache.commons.math3.distribution.BetaDistribution;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The sampler against Commons Math's Beta CDF (Kolmogorov–Smirnov), and its determinism. */
class BetaSamplerTest {

    @ParameterizedTest(name = "Beta({0}, {1})")
    @CsvSource({"1, 1", "0.5, 0.5", "0.2, 3", "2, 5", "30, 4", "900, 60", "0.05, 50", "5000, 5000"})
    void drawsFollowTheBetaDistribution(double a, double b) {
        BetaSampler sampler = new BetaSampler(new SplittableRandom(17));
        int n = 20_000;
        double[] x = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = sampler.sample(a, b);
            assertThat(x[i]).isBetween(0.0, 1.0);
        }
        Arrays.sort(x);
        BetaDistribution reference = new BetaDistribution(a, b);
        double d = 0;
        for (int i = 0; i < n; i++) {
            double f = reference.cumulativeProbability(x[i]);
            d = Math.max(d, Math.max(f - (double) i / n, (i + 1.0) / n - f));
        }
        // KS critical value at alpha = 0.001 is about 1.95 / sqrt(n)
        assertThat(d).isLessThan(1.95 / Math.sqrt(n));
    }

    @Test
    void sameStreamGivesTheSameDraws() {
        BetaSampler a = new BetaSampler(new SplittableRandom(4));
        BetaSampler b = new BetaSampler(new SplittableRandom(4));
        for (int i = 0; i < 1_000; i++) {
            assertThat(a.sample(0.7 + i % 5, 3)).isEqualTo(b.sample(0.7 + i % 5, 3));
        }
    }

    @Test
    void rejectsInvalidParameters() {
        BetaSampler s = new BetaSampler(new SplittableRandom(1));
        assertThatThrownBy(() -> s.sample(0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s.sample(1, Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s.sample(Double.POSITIVE_INFINITY, 1)).isInstanceOf(IllegalArgumentException.class);
    }
}
