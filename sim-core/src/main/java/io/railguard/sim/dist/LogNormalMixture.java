package io.railguard.sim.dist;

import java.util.List;
import java.util.random.RandomGenerator;

/** Mixture of log-normal components, e.g. most pending payments resolve in minutes and a tail in hours. */
public final class LogNormalMixture {

    private final Categorical pick;
    private final LogNormal[] components;

    public LogNormalMixture(double[] weights, List<LogNormal> components) {
        if (weights.length != components.size()) {
            throw new IllegalArgumentException("one weight per component is required");
        }
        this.pick = new Categorical(weights);
        this.components = components.toArray(LogNormal[]::new);
    }

    public double sample(RandomGenerator rng) {
        return components[pick.sample(rng)].sample(rng);
    }

    public long sampleLong(RandomGenerator rng, long min) {
        return Math.max(min, Math.round(sample(rng)));
    }
}
