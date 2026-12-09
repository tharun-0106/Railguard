package io.railguard.core.stats;

import java.util.Arrays;

/**
 * Monte Carlo estimate of P(arm p has the largest value) for independent random values, from
 * {@code M} independent draws per arm. Instead of using only the {@code M} joint draws, it counts
 * every one of the {@code M^K} combinations of the draws (one per arm):
 *
 * <pre>P̂(p) = (1 / M^K) · Σ_i Π_{q≠p} #{j : x_qj &lt; x_pi}</pre>
 *
 * which is unbiased, sums to 1 (up to ties, which are renormalised), and has far lower variance
 * than the plain joint-draw estimate. Cost: sort each arm's draws, then one merge pass per pair of arms.
 */
public final class ArgmaxPropensity {

    private ArgmaxPropensity() {}

    /**
     * @param draws {@code draws[p]} holds arm p's {@code M} draws; sorted in place
     * @return the estimated probability that each arm is the argmax
     */
    public static double[] estimate(double[][] draws) {
        int k = draws.length;
        if (k == 0) {
            throw new IllegalArgumentException("need at least one arm");
        }
        int longest = 0;
        for (double[] d : draws) {
            if (d.length == 0) {
                throw new IllegalArgumentException("need at least one draw per arm");
            }
            Arrays.sort(d);
            longest = Math.max(longest, d.length);
        }
        double[] combos = new double[longest];
        double[] weight = new double[k];
        double total = 0;
        for (int p = 0; p < k; p++) {
            double[] mine = draws[p];
            Arrays.fill(combos, 0, mine.length, 1.0);
            for (int q = 0; q < k; q++) {
                if (q == p) {
                    continue;
                }
                double[] other = draws[q];
                int below = 0; // draws of q strictly below mine[i]; mine is ascending, so it only grows
                for (int i = 0; i < mine.length; i++) {
                    while (below < other.length && other[below] < mine[i]) {
                        below++;
                    }
                    combos[i] *= below;
                }
            }
            double w = 0;
            for (int i = 0; i < mine.length; i++) {
                w += combos[i];
            }
            weight[p] = w;
            total += w;
        }
        if (total == 0) { // every combination tied: fall back to uniform
            Arrays.fill(weight, 1.0 / k);
            return weight;
        }
        for (int p = 0; p < k; p++) {
            weight[p] /= total;
        }
        return weight;
    }
}
