package io.railguard.core.routing;

import io.railguard.core.health.HealthDetector;
import io.railguard.core.health.HealthState;
import io.railguard.core.payment.PaymentContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Elimination wrapper for any routing policy (DESIGN §8.5). A PSP's health for a payment is the worse
 * of its own detector state and its (PSP, payer bank) state:
 * <ul>
 *   <li><b>HEALTHY</b> PSPs are routed by the wrapped policy, restricted to them;</li>
 *   <li><b>DEGRADED</b> PSPs, and DOWN PSPs whose cool-down has passed, are <i>probed</i>: each gets the
 *       attempt with probability {@code probeShare}, so its traffic share is capped at that;</li>
 *   <li><b>DOWN</b> PSPs in their cool-down get nothing.</li>
 * </ul>
 * If no PSP is healthy, the wrapped policy routes among the probed PSPs, or among all eligible PSPs if
 * none can be probed: a payment is never refused for health reasons.
 *
 * <p><b>Propensity.</b> With h healthy and d probed PSPs, a probe happens with probability d·ρ and
 * picks a probed PSP uniformly, so a probed PSP has propensity ρ and a healthy one (1 − d·ρ) times
 * its propensity under the wrapped policy restricted to the healthy set: exact, never 0. Probed
 * candidates carry their probe probability ρ as score. The wrapped policy decides on every attempt,
 * probe or not, so its random streams advance the same way.
 *
 * <p>The wrapper feeds every observation to the detector, then to the wrapped policy. With every PSP
 * healthy its decision is the wrapped policy's, renamed. Not thread-safe.
 */
public final class EliminatingPolicy implements RoutingPolicy {

    /** Suffix of an eliminating policy's name. */
    public static final String SUFFIX = "-elim";

    private final RoutingPolicy base;
    private final HealthDetector detector;
    private final List<String> psps;
    private final double probeShare;
    private final SplittableRandom probeRng;
    private final String name;

    /**
     * @param base       the wrapped policy
     * @param detector   health per PSP and (PSP, bank); fed by this wrapper
     * @param psps       the PSPs, in the wrapped policy's PSP set; the order probes are numbered in
     * @param probeShare ρ, probability of a probe per probed PSP; ρ·(K − 1) must be below 1
     * @param probeRng   stream for the probe draw
     */
    public EliminatingPolicy(RoutingPolicy base, HealthDetector detector, List<String> psps, double probeShare,
            SplittableRandom probeRng) {
        this.base = Objects.requireNonNull(base, "base");
        this.detector = Objects.requireNonNull(detector, "detector");
        this.psps = List.copyOf(Objects.requireNonNull(psps, "psps"));
        if (this.psps.isEmpty() || new HashSet<>(this.psps).size() != this.psps.size()) {
            throw new IllegalArgumentException("psps must be non-empty without duplicates: " + psps);
        }
        if (!(probeShare > 0) || probeShare * (this.psps.size() - 1) >= 1) {
            throw new IllegalArgumentException("probeShare must be positive with probeShare·(K − 1) < 1: "
                    + probeShare);
        }
        this.probeShare = probeShare;
        this.probeRng = Objects.requireNonNull(probeRng, "probeRng");
        this.name = base.name() + SUFFIX;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis) {
        return choose(context, nowMillis, null);
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis, Set<String> eligible) {
        return choose(context, nowMillis, Objects.requireNonNull(eligible, "eligible"));
    }

    /** {@code eligible} null: every PSP. */
    private Decision choose(PaymentContext context, long nowMillis, Set<String> eligible) {
        List<String> healthy = new ArrayList<>(psps.size());
        List<String> probed = new ArrayList<>(psps.size());
        List<String> excluded = new ArrayList<>(0);
        for (String psp : psps) {
            if (eligible != null && !eligible.contains(psp)) {
                continue;
            }
            if (detector.state(psp, context.bank()) == HealthState.HEALTHY) {
                healthy.add(psp);
            } else if (detector.probeable(psp, context.bank(), nowMillis)) {
                probed.add(psp);
            } else {
                excluded.add(psp);
            }
        }
        if (healthy.isEmpty() && probed.isEmpty() && excluded.isEmpty()) {
            throw new IllegalArgumentException("no eligible PSP among " + psps + ": " + eligible);
        }
        if (probed.isEmpty() && excluded.isEmpty()) {
            return rename(eligible == null ? base.route(context, nowMillis) : base.route(context, nowMillis,
                    eligible), null);
        }
        if (healthy.isEmpty()) {
            List<String> fallback = new ArrayList<>(probed.isEmpty() ? excluded : probed);
            Decision d = base.route(context, nowMillis, new HashSet<>(fallback));
            return rename(d, (probed.isEmpty() ? "no PSP healthy or probeable, all of " : "no PSP healthy, among ")
                    + fallback);
        }
        Decision d = base.route(context, nowMillis, new HashSet<>(healthy));
        double u = probeRng.nextDouble();
        double probeTotal = probeShare * probed.size();
        List<Decision.Candidate> candidates = new ArrayList<>(d.candidates());
        for (String psp : probed) {
            candidates.add(new Decision.Candidate(psp, probeShare));
        }
        String excludedText = excluded.isEmpty() ? "" : "; excluded " + excluded;
        if (u < probeTotal) {
            String psp = probed.get(Math.min(probed.size() - 1, (int) (u / probeShare)));
            return new Decision(name, candidates, psp, probeShare,
                    "probe " + psp + " (" + detector.state(psp, context.bank()) + ")" + excludedText);
        }
        return new Decision(name, candidates, d.chosenPsp(), (1 - probeTotal) * d.propensity(),
                d.reason() + (probed.isEmpty() ? "" : "; probing " + probed) + excludedText);
    }

    private Decision rename(Decision d, String note) {
        return new Decision(name, d.candidates(), d.chosenPsp(), d.propensity(),
                note == null ? d.reason() : d.reason() + "; " + note);
    }

    @Override
    public void observe(ObservedOutcome outcome) {
        detector.observe(outcome);
        base.observe(outcome);
    }
}
