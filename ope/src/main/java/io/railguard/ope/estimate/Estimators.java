package io.railguard.ope.estimate;

import java.util.ArrayList;
import java.util.List;

/** The evaluation grid: DM, IPS, SNIPS and DR, each with every censoring treatment (DESIGN §9). */
public final class Estimators {

    private Estimators() {}

    /** The 12 estimators, estimator-major, treatments in declaration order. */
    public static List<OffPolicyEstimator> grid() {
        List<OffPolicyEstimator> out = new ArrayList<>();
        for (CensoringTreatment t : CensoringTreatment.values()) {
            out.add(new DirectMethod(t));
        }
        for (CensoringTreatment t : CensoringTreatment.values()) {
            out.add(new Ips(t));
        }
        for (CensoringTreatment t : CensoringTreatment.values()) {
            out.add(new Snips(t));
        }
        for (CensoringTreatment t : CensoringTreatment.values()) {
            out.add(new DoublyRobust(t));
        }
        return List.copyOf(out);
    }
}
