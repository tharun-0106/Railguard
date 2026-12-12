package io.railguard.ope.estimate;

import io.railguard.core.routing.ActionProbabilities;
import io.railguard.ope.log.LogRecord;
import java.util.Objects;

/** The policy to evaluate, as off-policy estimators see it on each logged context. */
public interface TargetPolicy {

    String name();

    /**
     * The target's probability of each of the record's candidates, same order; or {@code null} if only
     * the chosen PSP's weight is known (the on-policy case).
     */
    double[] probabilities(LogRecord record);

    /** A stationary policy with a full action distribution. */
    static TargetPolicy of(String name, ActionProbabilities policy) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(policy, "policy");
        return new TargetPolicy() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public double[] probabilities(LogRecord record) {
                return policy.probabilities(record.context(), record.candidates());
            }
        };
    }

    /**
     * The logging policy itself. Every importance weight is 1 and the direct method uses the chosen
     * PSP's prediction, an unbiased stand-in for the logging policy's expectation over PSPs.
     */
    static TargetPolicy onPolicy(String name) {
        Objects.requireNonNull(name, "name");
        return new TargetPolicy() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public double[] probabilities(LogRecord record) {
                return null;
            }
        };
    }
}
