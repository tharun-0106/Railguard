package io.railguard.ope.estimate;

/**
 * Inverse propensity scoring. DROP: (1/n_obs) Σ_obs wᵢrᵢ. AS_FAILURE: (1/n) Σ wᵢrᵢ with pending
 * rows at r = 0. AWARE: (1/n) Σ_obs wᵢrᵢ / Gᵢ, Gᵢ the row's observe probability (IPCW).
 */
public record Ips(CensoringTreatment treatment) implements OffPolicyEstimator {

    @Override
    public String name() {
        return "ips-" + treatment.label();
    }

    @Override
    public double estimate(EvaluationSet d) {
        int count = d.count(treatment);
        if (count == 0) {
            return Double.NaN;
        }
        double sum = 0;
        for (int i = 0; i < d.n; i++) {
            if (d.observed[i] && d.reward[i] > 0) {
                double c = treatment == CensoringTreatment.AWARE ? 1.0 / d.observeProbability[i] : 1.0;
                sum += d.weight[i] * d.reward[i] * c;
            }
        }
        return sum / count;
    }
}
