package io.railguard.ope.estimate;

/** How an estimator handles rows still pending at the log cutoff (DESIGN §9). */
public enum CensoringTreatment {
    /** Naive A: drop pending rows, contexts included; the log is the observed rows only. */
    DROP("drop"),
    /** Naive B: a pending row counts as a failure. */
    AS_FAILURE("as-failure"),
    /** Inverse probability of censoring weights on observed rows; q(a) imputation in the outcome model. */
    AWARE("aware");

    private final String label;

    CensoringTreatment(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
