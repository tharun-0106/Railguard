package io.railguard.ope.estimate;

/** Direct method: the mean over kept rows of Σₐ π(a|x) m̂(a, x), with m̂ fitted under the treatment. */
public record DirectMethod(CensoringTreatment treatment) implements OffPolicyEstimator {

    @Override
    public String name() {
        return "dm-" + treatment.label();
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
            if (d.included(i, treatment)) {
                sum += d.directValue(i, m);
            }
        }
        return sum / count;
    }
}
