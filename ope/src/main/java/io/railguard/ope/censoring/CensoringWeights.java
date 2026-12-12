package io.railguard.ope.censoring;

import io.railguard.ope.log.LoggedRow;

/** What censoring-aware estimators need to know about each row of a log snapshot (DESIGN §9). */
public interface CensoringWeights {

    /**
     * For an observed row: the probability that a row like it, with its outcome, would have been
     * observed by its snapshot, given how long it had (its censoring age). 1 for a final response.
     * Inverse probability of censoring weights divide by it, so it must be positive.
     */
    double observeProbability(LoggedRow row);

    /** For a row pending at cutoff: q(a), the probability it eventually succeeds given it is still pending at its age. */
    double eventualSuccess(LoggedRow row);
}
