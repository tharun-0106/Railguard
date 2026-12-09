package io.railguard.core.stats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.SplittableRandom;
import org.apache.commons.math3.analysis.integration.SimpsonIntegrator;
import org.apache.commons.math3.distribution.BetaDistribution;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ArgmaxPropensityTest {

    static double[][] draws(BetaSampler sampler, double[][] params, int m) {
        double[][] d = new double[params.length][m];
        for (int p = 0; p < params.length; p++) {
            for (int i = 0; i < m; i++) {
                d[p][i] = sampler.sample(params[p][0], params[p][1]);
            }
        }
        return d;
    }

    /** Exact P(X_0 is the max) = ∫ f_0(x) Π_{q>0} F_q(x) dx, by numerical integration. */
    static double exactFirstIsMax(double[][] params) {
        BetaDistribution first = new BetaDistribution(params[0][0], params[0][1]);
        BetaDistribution[] others = new BetaDistribution[params.length - 1];
        for (int q = 1; q < params.length; q++) {
            others[q - 1] = new BetaDistribution(params[q][0], params[q][1]);
        }
        return new SimpsonIntegrator(1e-10, 1e-10, 3, 20).integrate(10_000_000, x -> {
            double v = first.density(x);
            for (BetaDistribution o : others) {
                v *= o.cumulativeProbability(x);
            }
            return v;
        }, 1e-9, 1 - 1e-9);
    }

    @ParameterizedTest(name = "Beta params {0}")
    @CsvSource(delimiter = '|', value = {
        "20,5 ; 15,5",
        "3,2 ; 2,3",
        "50,50 ; 45,55 ; 40,60",
        "8,2 ; 9,3 ; 30,10",
    })
    void averageEstimateMatchesTheExactProbability(String spec) {
        String[] arms = spec.split(";");
        double[][] params = new double[arms.length][2];
        for (int p = 0; p < arms.length; p++) {
            String[] ab = arms[p].trim().split(",");
            params[p][0] = Double.parseDouble(ab[0]);
            params[p][1] = Double.parseDouble(ab[1]);
        }
        double exact = exactFirstIsMax(params);
        BetaSampler sampler = new BetaSampler(new SplittableRandom(99));
        int reps = 2_000;
        double sum = 0;
        double sumSq = 0;
        for (int r = 0; r < reps; r++) {
            double e = ArgmaxPropensity.estimate(draws(sampler, params, 32))[0];
            sum += e;
            sumSq += e * e;
        }
        double mean = sum / reps;
        double sd = Math.sqrt(sumSq / reps - mean * mean);

        assertThat(mean).isCloseTo(exact, within(5 * sd / Math.sqrt(reps) + 1e-4));
        // the all-combinations estimate is much tighter than plain M = 32 joint draws (sd sqrt(p(1-p)/32))
        assertThat(sd).isLessThan(Math.sqrt(exact * (1 - exact) / 32));
    }

    @Test
    void estimatesSumToOne() {
        BetaSampler sampler = new BetaSampler(new SplittableRandom(1));
        double[] e = ArgmaxPropensity.estimate(draws(sampler, new double[][] {{2, 3}, {3, 2}, {5, 5}, {1, 1}}, 32));

        assertThat(e[0] + e[1] + e[2] + e[3]).isCloseTo(1.0, within(1e-12));
    }

    @Test
    void handComputedExample() {
        // arm 0 draws {1, 3}, arm 1 draws {2}: arm 0 wins 1 of 2 combinations
        double[] e = ArgmaxPropensity.estimate(new double[][] {{3, 1}, {2}});

        assertThat(e).containsExactly(0.5, 0.5);
    }

    @Test
    void fullyTiedDrawsGiveUniform() {
        double[] e = ArgmaxPropensity.estimate(new double[][] {{0.5, 0.5}, {0.5, 0.5}, {0.5, 0.5}});

        assertThat(e).containsExactly(1.0 / 3, 1.0 / 3, 1.0 / 3);
    }
}
