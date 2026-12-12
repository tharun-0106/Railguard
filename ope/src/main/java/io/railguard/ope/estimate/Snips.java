package io.railguard.ope.estimate;

/**
 * Self-normalised IPS: Σ wᵢrᵢ / Σ wᵢ. DROP sums over observed rows; AS_FAILURE over all rows (pending
 * at r = 0); AWARE over observed rows with each term divided by its observe probability.
 */
public record Snips(CensoringTreatment treatment) implements OffPolicyEstimator {

    @Override
    public String name() {
        return "snips-" + treatment.label();
    }

    @Override
    public double estimate(EvaluationSet d) {
        double num = 0;
        double den = 0;
        for (int i = 0; i < d.n; i++) {
            if (treatment == CensoringTreatment.AS_FAILURE && !d.observed[i]) {
                den += d.weight[i];
                continue;
            }
            if (!d.observed[i]) {
                continue;
            }
            double c = treatment == CensoringTreatment.AWARE ? 1.0 / d.observeProbability[i] : 1.0;
            num += d.weight[i] * d.reward[i] * c;
            den += d.weight[i] * c;
        }
        return den > 0 ? num / den : Double.NaN;
    }
}
