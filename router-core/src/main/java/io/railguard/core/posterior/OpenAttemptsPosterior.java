package io.railguard.core.posterior;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import io.railguard.core.routing.ObservedOutcome;
import io.railguard.core.routing.PendingAwarePosterior;
import io.railguard.core.routing.PseudoCounts;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Shared bookkeeping for pending-aware posteriors: the set of attempts whose outcome the router has
 * not learned yet, and pseudo-counts rebuilt from it when virtual time crosses a refresh boundary.
 *
 * <p>An attempt opens on a PENDING or TIMEOUT response and closes on its first final outcome. At a
 * refresh, every open attempt at least {@code minAgeMillis} old contributes, weighted by
 * {@code 2^(-age / weightHalfLife)}: the decay Thompson sampling would have given it had its outcome
 * been known at once. Open attempts are kept in insertion order, so sums are deterministic.
 */
abstract class OpenAttemptsPosterior implements PendingAwarePosterior {

    /** An attempt whose outcome is not known yet. {@code bank} is -1 for a bank the router does not know. */
    record OpenAttempt(long attemptId, int psp, PaymentMethod method, int bank, Kind kind, long startMillis) {}

    private final Map<String, Integer> pspIndex = new HashMap<>(); // lookup only
    private final Map<String, Integer> bankIndex = new HashMap<>(); // lookup only
    private final LinkedHashMap<Long, OpenAttempt> open = new LinkedHashMap<>();
    private final PseudoCounts counts;
    private final double weightHalfLifeMillis;
    private final long minAgeMillis;
    private final long refreshMillis;
    private long nextRefresh = Long.MIN_VALUE;

    OpenAttemptsPosterior(List<String> psps, List<String> banks, double weightHalfLifeMillis, long minAgeMillis,
            long refreshMillis) {
        Objects.requireNonNull(psps, "psps");
        Objects.requireNonNull(banks, "banks");
        if (psps.isEmpty() || new HashSet<>(psps).size() != psps.size() || new HashSet<>(banks).size() != banks.size()) {
            throw new IllegalArgumentException("psps must be non-empty; psps and banks must not repeat");
        }
        if (!(weightHalfLifeMillis > 0) || Double.isInfinite(weightHalfLifeMillis)) {
            throw new IllegalArgumentException("weightHalfLifeMillis must be positive: " + weightHalfLifeMillis);
        }
        if (minAgeMillis < 0 || refreshMillis <= 0) {
            throw new IllegalArgumentException("minAgeMillis must be >= 0 and refreshMillis > 0");
        }
        for (int i = 0; i < psps.size(); i++) {
            pspIndex.put(psps.get(i), i);
        }
        for (int i = 0; i < banks.size(); i++) {
            bankIndex.put(banks.get(i), i);
        }
        this.counts = new PseudoCounts(psps.size(), banks.size());
        this.weightHalfLifeMillis = weightHalfLifeMillis;
        this.minAgeMillis = minAgeMillis;
        this.refreshMillis = refreshMillis;
    }

    @Override
    public final void observe(ObservedOutcome outcome) {
        Integer p = pspIndex.get(outcome.psp());
        if (p == null) {
            return;
        }
        if (!outcome.outcome().isFinal()) {
            if (outcome.source() != ObservedOutcome.Source.RESPONSE || open.containsKey(outcome.attemptId())) {
                return; // a later "still pending" says nothing new
            }
            Integer b = bankIndex.get(outcome.bank());
            OpenAttempt a = new OpenAttempt(outcome.attemptId(), p, outcome.method(), b == null ? -1 : b,
                    Kind.of(outcome.outcome()), outcome.timeMillis());
            open.put(a.attemptId(), a);
            opened(a);
            return;
        }
        OpenAttempt a = open.remove(outcome.attemptId());
        if (a != null) {
            resolved(a, outcome);
        }
    }

    @Override
    public final PseudoCounts pseudoCounts(long nowMillis) {
        if (nowMillis >= nextRefresh) {
            refresh(nowMillis);
            nextRefresh = Math.floorDiv(nowMillis, refreshMillis) * refreshMillis + refreshMillis;
        }
        return counts;
    }

    /** Attempts open now. */
    public final int openCount() {
        return open.size();
    }

    private void refresh(long nowMillis) {
        beforeRefresh(nowMillis);
        counts.clear();
        for (OpenAttempt a : open.values()) {
            long age = nowMillis - a.startMillis();
            if (age < minAgeMillis) {
                continue;
            }
            double weight = StrictMath.pow(2.0, -age / weightHalfLifeMillis);
            contribute(a, age, weight, counts);
        }
    }

    /** An attempt became indeterminate. */
    void opened(OpenAttempt attempt) {}

    /** The router learned the final outcome of an open attempt. */
    void resolved(OpenAttempt attempt, ObservedOutcome outcome) {}

    /** Called at each refresh before any contribution. */
    void beforeRefresh(long nowMillis) {}

    /** Adds the attempt's pseudo-counts, already given its decay {@code weight}. */
    abstract void contribute(OpenAttempt attempt, long ageMillis, double weight, PseudoCounts counts);
}
