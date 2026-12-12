package io.railguard.ope.estimate;

/**
 * The direct method's outcome model m̂(a, x) (DESIGN §9): the mean outcome per (PSP, method, payer
 * bank) of the evaluation window's rows, each level shrunk toward its parent — (PSP, method), then
 * PSP, then the window's overall mean — with the parent worth {@link #PRIOR_STRENGTH} pseudo-rows.
 * A PSP the logging policy never chose in the window falls back to the overall mean. Which rows enter
 * and what a pending row counts as depend on the censoring treatment.
 */
final class OutcomeModel {

    /** Pseudo-rows a parent level is worth, as Thompson sampling's prior strength. Fixed a priori. */
    static final double PRIOR_STRENGTH = 10.0;

    private final double global;
    private final double[] psp;
    private final double[] pspMethod;
    private final double[] cell;
    private final int methods;
    private final int banks;

    private OutcomeModel(double global, double[] psp, double[] pspMethod, double[] cell, int methods, int banks) {
        this.global = global;
        this.psp = psp;
        this.pspMethod = pspMethod;
        this.cell = cell;
        this.methods = methods;
        this.banks = banks;
    }

    static OutcomeModel fit(EvaluationSet d, CensoringTreatment t) {
        int m = EvaluationSet.methods();
        int p = d.psps;
        int b = Math.max(1, d.banks);
        double[] sP = new double[p];
        double[] nP = new double[p];
        double[] sPm = new double[p * m];
        double[] nPm = new double[p * m];
        double[] sC = new double[p * m * b];
        double[] nC = new double[p * m * b];
        double sum = 0;
        int count = 0;
        for (int i = 0; i < d.n; i++) {
            if (!d.included(i, t)) {
                continue;
            }
            double y = d.outcome(i, t);
            int a = d.candidatePsp[i][d.chosen[i]];
            int pm = a * m + d.method[i];
            int c = pm * b + d.bank[i];
            sum += y;
            count++;
            sP[a] += y;
            nP[a]++;
            sPm[pm] += y;
            nPm[pm]++;
            sC[c] += y;
            nC[c]++;
        }
        double global = count == 0 ? Double.NaN : sum / count;
        double[] mP = new double[p];
        double[] mPm = new double[p * m];
        double[] mC = new double[p * m * b];
        for (int a = 0; a < p; a++) {
            mP[a] = shrink(sP[a], nP[a], global);
            for (int k = 0; k < m; k++) {
                int pm = a * m + k;
                mPm[pm] = shrink(sPm[pm], nPm[pm], mP[a]);
                for (int j = 0; j < b; j++) {
                    int c = pm * b + j;
                    mC[c] = shrink(sC[c], nC[c], mPm[pm]);
                }
            }
        }
        return new OutcomeModel(global, mP, mPm, mC, m, b);
    }

    private static double shrink(double sum, double n, double parent) {
        return (sum + PRIOR_STRENGTH * parent) / (n + PRIOR_STRENGTH);
    }

    double predict(int pspIndex, int method, int bank) {
        return cell[(pspIndex * methods + method) * banks + bank];
    }

    double global() {
        return global;
    }
}
