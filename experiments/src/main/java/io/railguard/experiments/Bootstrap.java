package io.railguard.experiments;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * Percentile bootstrap of the mean over seeds: resample the per-seed values with replacement
 * {@code resamples} times, take the 2.5th and 97.5th percentiles of the resampled means. The resampling
 * stream is seeded from a label (scenario, policy, metric), so reports are reproducible.
 */
public final class Bootstrap {

    public static final int RESAMPLES = 10_000;

    /** Mean and 95% CI; NaN everywhere if there are no finite values. */
    public record Ci(double mean, double low, double high, int n) {}

    private Bootstrap() {}

    /** NaN values (a metric undefined for a run) are left out. */
    public static Ci meanCi(double[] values, String label) {
        return meanCi(values, label, RESAMPLES);
    }

    static Ci meanCi(double[] values, String label, int resamples) {
        double[] x = Arrays.stream(values).filter(v -> !Double.isNaN(v)).toArray();
        int n = x.length;
        if (n == 0) {
            return new Ci(Double.NaN, Double.NaN, Double.NaN, 0);
        }
        double mean = mean(x);
        if (n == 1) {
            return new Ci(mean, mean, mean, 1);
        }
        SplittableRandom rng = new SplittableRandom(seedOf(label));
        double[] means = new double[resamples];
        for (int r = 0; r < resamples; r++) {
            double sum = 0;
            for (int i = 0; i < n; i++) {
                sum += x[rng.nextInt(n)];
            }
            means[r] = sum / n;
        }
        Arrays.sort(means);
        return new Ci(mean, percentile(means, 0.025), percentile(means, 0.975), n);
    }

    static double mean(double[] x) {
        double sum = 0;
        for (double v : x) {
            sum += v;
        }
        return sum / x.length;
    }

    /** Linear interpolation between closest ranks. */
    static double percentile(double[] sorted, double p) {
        double pos = p * (sorted.length - 1);
        int lo = (int) Math.floor(pos);
        int hi = Math.min(sorted.length - 1, lo + 1);
        return sorted[lo] + (pos - lo) * (sorted[hi] - sorted[lo]);
    }

    /** FNV-1a over the label, finished with SplitMix64. */
    static long seedOf(String label) {
        long h = 0xcbf29ce484222325L;
        for (byte b : label.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xff;
            h *= 0x100000001b3L;
        }
        h = (h ^ (h >>> 30)) * 0xbf58476d1ce4e5b9L;
        h = (h ^ (h >>> 27)) * 0x94d049bb133111ebL;
        return h ^ (h >>> 31);
    }
}
