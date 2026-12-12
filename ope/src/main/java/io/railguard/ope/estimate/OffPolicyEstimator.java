package io.railguard.ope.estimate;

/** Estimates a target policy's success rate on a log snapshot's contexts. */
public interface OffPolicyEstimator {

    /** Stable name, e.g. {@code dr-aware}. */
    String name();

    CensoringTreatment treatment();

    /** The estimated value in [0, 1] (IPS can exceed 1), or NaN when the data cannot support one. */
    double estimate(EvaluationSet data);
}
