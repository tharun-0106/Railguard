package io.railguard.sim.dist;

import java.util.random.RandomGenerator;

/**
 * Log-normal distribution parameterised by its median and the standard deviation of the underlying
 * normal ({@code sigma}).
 */
public record LogNormal(double median, double sigma) {

    public LogNormal {
        if (!(median > 0) || Double.isInfinite(median)) {
            throw new IllegalArgumentException("median must be positive and finite: " + median);
        }
        if (!(sigma >= 0) || Double.isInfinite(sigma)) {
            throw new IllegalArgumentException("sigma must be non-negative and finite: " + sigma);
        }
    }

    public double sample(RandomGenerator rng) {
        return median * Math.exp(sigma * rng.nextGaussian());
    }

    /** Sample rounded to a whole number of milliseconds (or paise), at least {@code min}. */
    public long sampleLong(RandomGenerator rng, long min) {
        return Math.max(min, Math.round(sample(rng)));
    }
}
