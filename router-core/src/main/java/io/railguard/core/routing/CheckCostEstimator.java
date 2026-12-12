package io.railguard.core.routing;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Estimated status-check cost per payment, ĉ, for feedback-cost-aware routing (DESIGN §8.3): how many
 * status checks a payment sent to PSP p from payer bank b is expected to consume,
 * {@code ĉ(p, b) = r̂(p, b) · k̂(p)}.
 *
 * <ul>
 *   <li><b>r̂(p, b)</b>, the indeterminate rate: the decayed share of p's responses for bank b that were
 *       pending or timed out (15-min half-life, like Thompson sampling's counts). The PSP level starts
 *       from a prior rate of 2% worth 50 responses; the (PSP, bank) level shrinks toward the PSP level
 *       with a weight of 10 responses.</li>
 *   <li><b>k̂(p)</b>, checks per indeterminate attempt: decayed status checks sent for p's attempts over
 *       decayed indeterminate responses of p (60-min half-life, like the resolution survival curves),
 *       with a prior of 1 check worth 20 attempts.</li>
 * </ul>
 *
 * <p>It learns only from what the router sees: responses through {@link #observe} and the checks it
 * actually sent through {@link #checkSent}. Parameters were fixed before any run, not tuned. Not
 * thread-safe; calls come in time order.
 */
public final class CheckCostEstimator {

    /**
     * @param rateHalfLifeMillis   decay of the indeterminate-rate counts
     * @param priorRate            PSP-level prior indeterminate rate
     * @param priorRateWeight      responses the PSP-level prior is worth
     * @param bankStrength         responses the PSP-level rate is worth as the (PSP, bank) prior
     * @param checksHalfLifeMillis decay of the checks-per-indeterminate counts
     * @param priorChecks          prior checks per indeterminate attempt
     * @param priorChecksWeight    indeterminate attempts that prior is worth
     */
    public record Config(double rateHalfLifeMillis, double priorRate, double priorRateWeight, double bankStrength,
            double checksHalfLifeMillis, double priorChecks, double priorChecksWeight) {
        public Config {
            positive("rateHalfLifeMillis", rateHalfLifeMillis);
            positive("checksHalfLifeMillis", checksHalfLifeMillis);
            positive("priorRateWeight", priorRateWeight);
            positive("bankStrength", bankStrength);
            positive("priorChecksWeight", priorChecksWeight);
            if (!(priorRate >= 0 && priorRate <= 1)) {
                throw new IllegalArgumentException("priorRate must be in [0, 1]: " + priorRate);
            }
            if (!(priorChecks >= 0) || Double.isInfinite(priorChecks)) {
                throw new IllegalArgumentException("priorChecks must be non-negative: " + priorChecks);
            }
        }

        /** Fixed before any run, not tuned (DESIGN §8.3). */
        public static Config defaults() {
            return new Config(15 * 60_000.0, 0.02, 50, 10, 60 * 60_000.0, 1.0, 20);
        }

        private static void positive(String name, double v) {
            if (!(v > 0) || Double.isInfinite(v)) {
                throw new IllegalArgumentException(name + " must be positive and finite: " + v);
            }
        }
    }

    private final List<String> psps;
    private final List<String> banks;
    private final Map<String, Integer> pspIndex = new HashMap<>(); // lookup only
    private final Map<String, Integer> bankIndex = new HashMap<>(); // lookup only
    private final Config config;
    // "success" = indeterminate response, "failure" = final response
    private final ObservedStats pspRate;
    private final ObservedStats bankRate;
    // "success" = a status check sent, "failure" = an indeterminate response
    private final ObservedStats checks;

    public CheckCostEstimator(List<String> psps, List<String> banks, Config config) {
        this.psps = List.copyOf(Objects.requireNonNull(psps, "psps"));
        this.banks = List.copyOf(Objects.requireNonNull(banks, "banks"));
        if (this.psps.isEmpty() || new HashSet<>(this.psps).size() != this.psps.size()) {
            throw new IllegalArgumentException("psps must be non-empty without duplicates: " + psps);
        }
        if (new HashSet<>(this.banks).size() != this.banks.size()) {
            throw new IllegalArgumentException("banks must not repeat: " + banks);
        }
        for (int i = 0; i < this.psps.size(); i++) {
            pspIndex.put(this.psps.get(i), i);
        }
        for (int i = 0; i < this.banks.size(); i++) {
            bankIndex.put(this.banks.get(i), i);
        }
        this.config = Objects.requireNonNull(config, "config");
        int k = this.psps.size();
        pspRate = new ObservedStats(k, config.rateHalfLifeMillis());
        bankRate = new ObservedStats(Math.max(1, k * this.banks.size()), config.rateHalfLifeMillis());
        checks = new ObservedStats(k, config.checksHalfLifeMillis());
    }

    public List<String> psps() {
        return psps;
    }

    public List<String> banks() {
        return banks;
    }

    /** Learns from PSP responses; webhooks and status-check answers carry no cost information and are ignored. */
    public void observe(ObservedOutcome outcome) {
        if (outcome.source() != ObservedOutcome.Source.RESPONSE) {
            return;
        }
        Integer p = pspIndex.get(outcome.psp());
        if (p == null) {
            return;
        }
        boolean indeterminate = !outcome.outcome().isFinal();
        long t = outcome.timeMillis();
        pspRate.record(p, t, indeterminate);
        Integer b = bankIndex.get(outcome.bank());
        if (b != null) {
            bankRate.record(p * banks.size() + b, t, indeterminate);
        }
        if (indeterminate) {
            checks.record(p, t, false);
        }
    }

    /** A status check of one of {@code psp}'s attempts was sent to the status API at {@code timeMillis}. */
    public void checkSent(String psp, long timeMillis) {
        Integer p = pspIndex.get(psp);
        if (p != null) {
            checks.record(p, timeMillis, true);
        }
    }

    /** ĉ for PSP {@code psp} and payer bank {@code bank} at {@code nowMillis}; unknown bank: PSP level only. */
    public double cost(String psp, String bank, long nowMillis) {
        Integer p = pspIndex.get(psp);
        if (p == null) {
            throw new IllegalArgumentException("unknown PSP " + psp);
        }
        return cost(p, bankIndex.get(bank), nowMillis);
    }

    /** ĉ by PSP index; {@code bank} null for the PSP level only. */
    double cost(int p, Integer bank, long nowMillis) {
        return indeterminateRate(p, bank, nowMillis) * checksPerIndeterminate(p, nowMillis);
    }

    /** r̂(p, b), or r̂(p) when {@code bank} is null. */
    double indeterminateRate(int p, Integer bank, long now) {
        double w0 = config.priorRateWeight();
        double rate = (pspRate.successes(p, now) + w0 * config.priorRate())
                / (pspRate.successes(p, now) + pspRate.failures(p, now) + w0);
        if (bank == null) {
            return rate;
        }
        int key = p * banks.size() + bank;
        double m = config.bankStrength();
        double ind = bankRate.successes(key, now);
        return (ind + m * rate) / (ind + bankRate.failures(key, now) + m);
    }

    /** k̂(p). */
    double checksPerIndeterminate(int p, long now) {
        double w = config.priorChecksWeight();
        return (checks.successes(p, now) + w * config.priorChecks()) / (checks.failures(p, now) + w);
    }
}
