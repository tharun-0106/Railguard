package io.railguard.core.routing;

import io.railguard.core.payment.PaymentMethod;
import java.util.Arrays;

/**
 * Fractional successes and failures that a {@link PendingAwarePosterior} adds to Thompson sampling's
 * observed counts, at the same three levels: PSP, (PSP, method) and (PSP, method, bank). Keys use
 * Thompson sampling's layout: PSP index {@code p}, method key {@code p·M + m}, bank key
 * {@code (p·M + m)·B + b}, in the order of the PSP and bank lists both were built with.
 */
public final class PseudoCounts {

    private static final int METHODS = PaymentMethod.values().length;

    private final int banks;
    private final double[] pspSuccesses;
    private final double[] pspFailures;
    private final double[] methodSuccesses;
    private final double[] methodFailures;
    private final double[] bankSuccesses;
    private final double[] bankFailures;

    public PseudoCounts(int psps, int banks) {
        if (psps <= 0 || banks < 0) {
            throw new IllegalArgumentException("need at least one PSP and no negative bank count");
        }
        this.banks = banks;
        pspSuccesses = new double[psps];
        pspFailures = new double[psps];
        methodSuccesses = new double[psps * METHODS];
        methodFailures = new double[psps * METHODS];
        bankSuccesses = new double[Math.max(1, psps * METHODS * banks)];
        bankFailures = new double[Math.max(1, psps * METHODS * banks)];
    }

    public void clear() {
        for (double[] a : new double[][] {pspSuccesses, pspFailures, methodSuccesses, methodFailures, bankSuccesses,
            bankFailures}) {
            Arrays.fill(a, 0);
        }
    }

    /** Adds to every level of (psp, method, bank); {@code bank} -1 (unknown bank) skips the bank level. */
    public void add(int psp, PaymentMethod method, int bank, double successes, double failures) {
        int methodKey = psp * METHODS + method.ordinal();
        pspSuccesses[psp] += successes;
        pspFailures[psp] += failures;
        methodSuccesses[methodKey] += successes;
        methodFailures[methodKey] += failures;
        if (bank >= 0) {
            bankSuccesses[methodKey * banks + bank] += successes;
            bankFailures[methodKey * banks + bank] += failures;
        }
    }

    public double pspSuccesses(int psp) {
        return pspSuccesses[psp];
    }

    public double pspFailures(int psp) {
        return pspFailures[psp];
    }

    public double methodSuccesses(int methodKey) {
        return methodSuccesses[methodKey];
    }

    public double methodFailures(int methodKey) {
        return methodFailures[methodKey];
    }

    public double bankSuccesses(int bankKey) {
        return bankSuccesses[bankKey];
    }

    public double bankFailures(int bankKey) {
        return bankFailures[bankKey];
    }
}
