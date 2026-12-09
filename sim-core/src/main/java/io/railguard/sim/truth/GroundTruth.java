package io.railguard.sim.truth;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.sim.audit.AuditTrail;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Simulator ground truth for evaluation only: per simulated minute of the arrival window, the
 * probability that an attempt started then on (PSP, method, amount band, bank) eventually moves money
 * (immediate success, or pending or timed out and finally successful). Includes incidents, peak load
 * and status-API overload as they stood at the start of the minute.
 *
 * <p>Invariant R8: routers and estimators never read this. Until the run has finished, every read is
 * reported to the {@link AuditTrail} as a violation and returns no data (NaN, or null for
 * {@link #bestPsp}).
 */
public final class GroundTruth {

    private final long startMillis;
    private final int minutes;
    private final List<String> pspIds;
    private final List<String> bankIds;
    private final List<PaymentMethod> methods;
    private final int bands;
    private final double[] probability; // [minute][psp][method][band][bank]
    private final double[] weight;       // [method][band][bank], share of intents
    private final AuditTrail audit;
    private final LongSupplier clock;
    private boolean finished;

    GroundTruth(long startMillis, int minutes, List<String> pspIds, List<String> bankIds, List<PaymentMethod> methods,
            int bands, AuditTrail audit, LongSupplier clock) {
        this.startMillis = startMillis;
        this.minutes = minutes;
        this.pspIds = List.copyOf(pspIds);
        this.bankIds = List.copyOf(bankIds);
        this.methods = List.copyOf(methods);
        this.bands = bands;
        this.probability = new double[minutes * cellsPerMinute()];
        this.weight = new double[methods.size() * bands * bankIds.size()];
        this.audit = audit;
        this.clock = clock;
    }

    /** Arrival-window minutes covered. */
    public int minutes() {
        return minutes;
    }

    public long startMillis() {
        return startMillis;
    }

    public List<String> pspIds() {
        return pspIds;
    }

    /** True once the run has finished and ground truth may be read. */
    public boolean readable() {
        return finished;
    }

    /** Probability that an attempt on this PSP and segment, started at {@code timeMillis}, eventually succeeds. */
    public double successProbability(String psp, PaymentMethod method, int band, String bank, long timeMillis) {
        if (!allowRead("successProbability")) {
            return Double.NaN;
        }
        return probability[index(minuteOf(timeMillis), pspIndex(psp), methodIndex(method), bandIndex(band),
                bankIndex(bank))];
    }

    /** Success probability of {@code psp} at {@code timeMillis}, weighted by the run's traffic mix of segments. */
    public double pspSuccessProbability(String psp, long timeMillis) {
        if (!allowRead("pspSuccessProbability")) {
            return Double.NaN;
        }
        int minute = minuteOf(timeMillis);
        int p = pspIndex(psp);
        double total = 0;
        double mass = 0;
        for (int m = 0; m < methods.size(); m++) {
            for (int band = 0; band < bands; band++) {
                for (int b = 0; b < bankIds.size(); b++) {
                    double w = weight[(m * bands + band) * bankIds.size() + b];
                    total += w * probability[index(minute, p, m, band, b)];
                    mass += w;
                }
            }
        }
        return mass > 0 ? total / mass : Double.NaN;
    }

    /**
     * Mean success probability over {@code psps} (equally weighted) for traffic on {@code methods} and
     * {@code banks}, weighted by the run's traffic mix of those segments. Describes an incident's targets.
     */
    public double meanSuccessProbability(List<String> psps, List<PaymentMethod> methods, List<String> banks,
            long timeMillis) {
        if (!allowRead("meanSuccessProbability")) {
            return Double.NaN;
        }
        int minute = minuteOf(timeMillis);
        double sum = 0;
        for (String psp : psps) {
            int p = pspIndex(psp);
            double total = 0;
            double mass = 0;
            for (PaymentMethod method : methods) {
                int m = methodIndex(method);
                for (int band = 0; band < bands; band++) {
                    for (String bank : banks) {
                        int b = bankIndex(bank);
                        double w = weight[(m * bands + band) * bankIds.size() + b];
                        total += w * probability[index(minute, p, m, band, b)];
                        mass += w;
                    }
                }
            }
            sum += mass > 0 ? total / mass : Double.NaN;
        }
        return sum / psps.size();
    }

    /** PSP with the highest success probability for the segment at {@code timeMillis}; ties go to the first listed. */
    public String bestPsp(PaymentMethod method, int band, String bank, long timeMillis) {
        if (!allowRead("bestPsp")) {
            return null;
        }
        int minute = minuteOf(timeMillis);
        int m = methodIndex(method);
        int b = bankIndex(bank);
        int best = 0;
        for (int p = 1; p < pspIds.size(); p++) {
            if (probability[index(minute, p, m, band, b)] > probability[index(minute, best, m, band, b)]) {
                best = p;
            }
        }
        return pspIds.get(best);
    }

    /** Equal when it describes the same world: same ids, window, probabilities and traffic mix. */
    @Override
    public boolean equals(Object o) {
        return o instanceof GroundTruth g && startMillis == g.startMillis && minutes == g.minutes && bands == g.bands
                && pspIds.equals(g.pspIds) && bankIds.equals(g.bankIds) && methods.equals(g.methods)
                && Arrays.equals(probability, g.probability) && Arrays.equals(weight, g.weight);
    }

    @Override
    public int hashCode() {
        return Objects.hash(startMillis, minutes, pspIds, bankIds, Arrays.hashCode(probability));
    }

    @Override
    public String toString() {
        return "GroundTruth[" + minutes + " min, " + pspIds.size() + " PSPs, " + bankIds.size() + " banks]";
    }

    // --- written by the recorder ---

    void set(int minute, int psp, int method, int band, int bank, double value) {
        probability[index(minute, psp, method, band, bank)] = value;
    }

    void addWeight(int method, int band, int bank) {
        weight[(method * bands + band) * bankIds.size() + bank]++;
    }

    void finish() {
        finished = true;
    }

    private boolean allowRead(String what) {
        if (!finished) {
            audit.groundTruthRead(clock.getAsLong(), what);
        }
        return finished;
    }

    private int cellsPerMinute() {
        return pspIds.size() * methods.size() * bands * bankIds.size();
    }

    private int index(int minute, int psp, int method, int band, int bank) {
        return (((minute * pspIds.size() + psp) * methods.size() + method) * bands + band) * bankIds.size() + bank;
    }

    private int minuteOf(long timeMillis) {
        long minute = Math.floorDiv(timeMillis - startMillis, 60_000L);
        if (minute < 0 || minute >= minutes) {
            throw new IllegalArgumentException("time outside the arrival window: " + timeMillis);
        }
        return (int) minute;
    }

    private int pspIndex(String psp) {
        return indexOf(pspIds, psp, "psp");
    }

    private int bankIndex(String bank) {
        return indexOf(bankIds, bank, "bank");
    }

    private int methodIndex(PaymentMethod method) {
        return indexOf(methods, method, "method");
    }

    private int bandIndex(int band) {
        if (band < 0 || band >= bands) {
            throw new IllegalArgumentException("unknown amount band " + band);
        }
        return band;
    }

    private static <T> int indexOf(List<T> list, T value, String what) {
        int i = list.indexOf(value);
        if (i < 0) {
            throw new IllegalArgumentException("unknown " + what + " " + value);
        }
        return i;
    }
}
