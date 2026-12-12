package io.railguard.core.health;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.routing.ObservedOutcome;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One-sided Bernoulli CUSUM outage detector (DESIGN §8.5), one key per PSP and one per (PSP, bank).
 *
 * <p><b>Signal.</b> Per attempt, one technical-failure indicator: 1 for a technical decline or a
 * timeout response, 0 for a success. A timeout counts when it happens (the PSP failed to answer), so
 * its later resolution is ignored. A pending attempt counts when its final outcome is observed, by
 * webhook or status check. Business declines and pending responses say nothing about the PSP.
 *
 * <p><b>Reference.</b> p₀ is a time-decayed failure rate of the key ({@code referenceHalfLifeMillis}),
 * shrunk toward {@code priorRate} with {@code priorWeight} pseudo-observations and floored at
 * {@code minRate}. It learns only while the key is healthy, so an outage never becomes the norm.
 *
 * <p><b>Alarm.</b> S = max(0, S + llr), with llr the log-likelihood ratio of the observation under
 * p₁ = p₀ + {@code shift} against p₀. S ≥ {@code alarmThreshold} makes a healthy key DEGRADED; S ≥
 * {@code downThreshold} makes it DOWN, from either state.
 *
 * <p><b>Recovery (hysteresis).</b> While unhealthy, R = max(0, R − llr) accumulates evidence that the
 * rate is back at p₀. The key returns to HEALTHY when R ≥ {@code recoveryThreshold} and it has been in
 * its current state for at least {@code cooldownMillis}; S and R restart from 0. A DOWN key also gets
 * no probe traffic until the cool-down has passed ({@link #probeable}).
 *
 * <p>Deterministic: arrays indexed by key, {@link StrictMath}, no iteration over hashed collections.
 */
public final class CusumDetector implements HealthDetector {

    /**
     * @param shift                   δ: the failure-rate increase the CUSUM is tuned to detect
     * @param alarmThreshold          h₁ (DEGRADED)
     * @param downThreshold           h₂ (DOWN), at least h₁
     * @param recoveryThreshold       h_r (back to HEALTHY)
     * @param cooldownMillis          minimum time in an unhealthy state; DOWN gets no probes before it ends
     * @param referenceHalfLifeMillis half-life of the reference rate's decayed counts
     * @param priorRate               reference rate before any data
     * @param priorWeight             pseudo-observations the prior rate is worth
     * @param minRate                 floor of the reference rate
     */
    public record Config(double shift, double alarmThreshold, double downThreshold, double recoveryThreshold,
            long cooldownMillis, double referenceHalfLifeMillis, double priorRate, double priorWeight,
            double minRate) {

        public Config {
            requireIn("shift", shift, 0, 0.5);
            if (!(alarmThreshold > 0) || Double.isInfinite(alarmThreshold)) {
                throw new IllegalArgumentException("alarmThreshold must be positive: " + alarmThreshold);
            }
            if (!(downThreshold >= alarmThreshold) || Double.isInfinite(downThreshold)) {
                throw new IllegalArgumentException("downThreshold must be finite and at least alarmThreshold");
            }
            if (!(recoveryThreshold > 0) || Double.isInfinite(recoveryThreshold)) {
                throw new IllegalArgumentException("recoveryThreshold must be positive: " + recoveryThreshold);
            }
            if (cooldownMillis < 0) {
                throw new IllegalArgumentException("cooldownMillis must not be negative: " + cooldownMillis);
            }
            if (!(referenceHalfLifeMillis > 0) || Double.isInfinite(referenceHalfLifeMillis)) {
                throw new IllegalArgumentException("referenceHalfLifeMillis must be positive and finite");
            }
            requireIn("priorRate", priorRate, 0, 0.5);
            if (!(priorWeight > 0) || Double.isInfinite(priorWeight)) {
                throw new IllegalArgumentException("priorWeight must be positive: " + priorWeight);
            }
            requireIn("minRate", minRate, 0, 0.5);
        }

        /** h₂ / h₁, fixed before any run. */
        public static final double DOWN_RATIO = 2.0;

        /**
         * The tuned parameters (δ, h₁) with everything else fixed before any run, not tuned: h₂ = 2·h₁,
         * h_r = 3, 5-min cool-down, 60-min reference half-life, prior rate 1% worth 50 observations,
         * reference floor 0.2%.
         */
        public static Config of(double shift, double alarmThreshold) {
            return new Config(shift, alarmThreshold, DOWN_RATIO * alarmThreshold, 3.0, 5 * 60_000L,
                    60 * 60_000.0, 0.01, 50, 0.002);
        }

        private static void requireIn(String name, double v, double lowExclusive, double highInclusive) {
            if (!(v > lowExclusive && v <= highInclusive)) {
                throw new IllegalArgumentException(name + " must be in (" + lowExclusive + ", " + highInclusive
                        + "]: " + v);
            }
        }
    }

    private static final double MAX_ALTERNATIVE = 0.99;

    private final List<String> psps;
    private final List<String> banks;
    private final Map<String, Integer> pspIndex = new HashMap<>(); // lookup only
    private final Map<String, Integer> bankIndex = new HashMap<>(); // lookup only
    private final Config config;
    private final HealthListener listener;
    // Attempts whose timeout already counted as a failure. Lookup only.
    private final Set<Long> timedOut = new HashSet<>();
    // per key: PSP p at p, (p, b) at K + p·B + b
    private final double[] refTrials;
    private final double[] refFailures;
    private final long[] refTime;
    private final double[] alarm;
    private final double[] recovery;
    private final HealthState[] state;
    private final long[] since;

    public CusumDetector(List<String> psps, List<String> banks, Config config, HealthListener listener) {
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
        this.listener = Objects.requireNonNull(listener, "listener");
        int keys = this.psps.size() * (1 + this.banks.size());
        refTrials = new double[keys];
        refFailures = new double[keys];
        refTime = new long[keys];
        alarm = new double[keys];
        recovery = new double[keys];
        state = new HealthState[keys];
        since = new long[keys];
        Arrays.fill(state, HealthState.HEALTHY);
    }

    public Config config() {
        return config;
    }

    @Override
    public void observe(ObservedOutcome o) {
        int failure = signal(o);
        if (failure < 0) {
            return;
        }
        Integer p = pspIndex.get(o.psp());
        if (p == null) {
            return;
        }
        update(p, p, -1, o.timeMillis(), failure == 1);
        Integer b = bankIndex.get(o.bank());
        if (b != null) {
            update(bankKey(p, b), p, b, o.timeMillis(), failure == 1);
        }
    }

    /** 1 failure, 0 success, -1 no signal. */
    private int signal(ObservedOutcome o) {
        Outcome outcome = o.outcome();
        if (o.source() == ObservedOutcome.Source.RESPONSE) {
            return switch (outcome) {
                case Outcome.Success s -> 0;
                case Outcome.TechnicalDecline d -> 1;
                case Outcome.Timeout t -> {
                    timedOut.add(o.attemptId());
                    yield 1;
                }
                case Outcome.BusinessDecline d -> -1;
                case Outcome.Pending q -> -1;
            };
        }
        if (!outcome.isFinal() || timedOut.remove(o.attemptId())) {
            return -1;
        }
        return switch (outcome) {
            case Outcome.Success s -> 0;
            case Outcome.TechnicalDecline d -> 1;
            default -> -1;
        };
    }

    private void update(int key, int p, int b, long t, boolean failure) {
        double p0 = reference(key, t);
        double p1 = Math.min(MAX_ALTERNATIVE, p0 + config.shift());
        double llr = failure ? StrictMath.log(p1 / p0) : StrictMath.log((1 - p1) / (1 - p0));
        alarm[key] = Math.max(0, alarm[key] + llr);
        HealthState before = state[key];
        if (before == HealthState.HEALTHY) {
            learn(key, t, failure);
            if (alarm[key] >= config.downThreshold()) {
                move(key, p, b, t, HealthState.DOWN);
            } else if (alarm[key] >= config.alarmThreshold()) {
                move(key, p, b, t, HealthState.DEGRADED);
            }
            return;
        }
        recovery[key] = Math.max(0, recovery[key] - llr);
        if (before == HealthState.DEGRADED && alarm[key] >= config.downThreshold()) {
            move(key, p, b, t, HealthState.DOWN);
        } else if (recovery[key] >= config.recoveryThreshold() && t - since[key] >= config.cooldownMillis()) {
            move(key, p, b, t, HealthState.HEALTHY);
        }
    }

    private void move(int key, int p, int b, long t, HealthState to) {
        HealthState from = state[key];
        double statistic = alarm[key];
        state[key] = to;
        since[key] = t;
        recovery[key] = 0;
        if (to == HealthState.HEALTHY) {
            alarm[key] = 0;
        }
        listener.onTransition(new HealthTransition(t, psps.get(p), b < 0 ? null : banks.get(b), from, to, statistic));
    }

    /** Reference failure rate p₀ of the key at {@code t}, from counts decayed to {@code t}. */
    private double reference(int key, long t) {
        double trials = refTrials[key];
        double failures = refFailures[key];
        if (trials > 0 && t != refTime[key]) {
            double decay = StrictMath.pow(2.0, -(t - refTime[key]) / config.referenceHalfLifeMillis());
            trials *= decay;
            failures *= decay;
        }
        double rate = (failures + config.priorWeight() * config.priorRate()) / (trials + config.priorWeight());
        return Math.min(0.5, Math.max(config.minRate(), rate));
    }

    private void learn(int key, long t, boolean failure) {
        if (refTrials[key] > 0 && t != refTime[key]) {
            double decay = StrictMath.pow(2.0, -(t - refTime[key]) / config.referenceHalfLifeMillis());
            refTrials[key] *= decay;
            refFailures[key] *= decay;
        }
        refTime[key] = t;
        refTrials[key] += 1;
        if (failure) {
            refFailures[key] += 1;
        }
    }

    @Override
    public HealthState state(String psp, String bank) {
        Integer p = pspIndex.get(psp);
        if (p == null) {
            return HealthState.HEALTHY;
        }
        Integer b = bankIndex.get(bank);
        return b == null ? state[p] : state[p].worst(state[bankKey(p, b)]);
    }

    /** State of the PSP-level key alone. */
    public HealthState pspState(String psp) {
        Integer p = pspIndex.get(psp);
        return p == null ? HealthState.HEALTHY : state[p];
    }

    @Override
    public boolean probeable(String psp, String bank, long nowMillis) {
        Integer p = pspIndex.get(psp);
        if (p == null) {
            return true;
        }
        if (coolingDown(p, nowMillis)) {
            return false;
        }
        Integer b = bankIndex.get(bank);
        return b == null || !coolingDown(bankKey(p, b), nowMillis);
    }

    @Override
    public double suspicion(String psp, String bank) {
        Integer p = pspIndex.get(psp);
        if (p == null) {
            return 0;
        }
        double s = alarm[p];
        Integer b = bankIndex.get(bank);
        if (b != null) {
            s = Math.max(s, alarm[bankKey(p, b)]);
        }
        return Math.min(1.0, s / config.alarmThreshold());
    }

    private boolean coolingDown(int key, long now) {
        return state[key] == HealthState.DOWN && now - since[key] < config.cooldownMillis();
    }

    private int bankKey(int p, int b) {
        return psps.size() + p * banks.size() + b;
    }
}
