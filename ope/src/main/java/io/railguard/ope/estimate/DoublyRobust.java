package io.railguard.ope.estimate;

/**
 * Doubly robust: the direct method plus an importance-weighted residual, with m̂ fitted under the same
 * treatment. DROP: (1/n_obs) Σ_obs [DMᵢ + wᵢ(rᵢ − m̂ᵢ)]. AS_FAILURE: (1/n) Σ [DMᵢ + wᵢ(yᵢ − m̂ᵢ)] with
 * yᵢ = 0 for pending rows. AWARE: (1/n) Σ DMᵢ + (1/n) Σ_obs wᵢ(rᵢ − m̂ᵢ) / Gᵢ, where m̂ imputes q(a)
 * for pending rows and Gᵢ is the observe probability.
 */
public record DoublyRobust(CensoringTreatment treatment) implements OffPolicyEstimator {

    @Override
    public String name() {
        return "dr-" + treatment.label();
    }

    @Override
    public double estimate(EvaluationSet d) {
        int count = d.count(treatment);
        if (count == 0) {
            return Double.NaN;
        }
        OutcomeModel m = d.model(treatment);
        double sum = 0;
        for (int i = 0; i < d.n; i++) {
            if (!d.included(i, treatment)) {
                continue;
            }
            sum += d.directValue(i, m);
            double residual;
            double c = 1.0;
            if (d.observed[i]) {
                residual = d.reward[i] - d.chosenPrediction(i, m);
                if (treatment == CensoringTreatment.AWARE) {
                    c = 1.0 / d.observeProbability[i];
                }
            } else if (treatment == CensoringTreatment.AS_FAILURE) {
                residual = 0.0 - d.chosenPrediction(i, m);
            } else {
                residual = 0.0; // AWARE: censored rows carry no residual; IPCW reweights the observed ones
            }
            sum += d.weight[i] * c * residual;
        }
        return sum / count;
    }
}
