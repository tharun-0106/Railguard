package io.railguard.sim.world;

import io.railguard.core.payment.PaymentContext;
import io.railguard.core.routing.Decision;
import java.util.List;

/**
 * The trivial static router: every attempt goes to one PSP, propensity 1. Never cascades and never
 * checks status; pending payments resolve by webhook or not at all. Used to show that every scenario
 * runs clean; not a routing baseline.
 */
public final class FixedPspRouter implements SimRouter {

    private final Decision decision;

    public FixedPspRouter(List<String> pspIds, String psp) {
        if (!pspIds.contains(psp)) {
            throw new IllegalArgumentException("unknown PSP " + psp + "; scenario has " + pspIds);
        }
        List<Decision.Candidate> candidates = pspIds.stream()
                .map(id -> new Decision.Candidate(id, id.equals(psp) ? 1.0 : 0.0))
                .toList();
        this.decision = new Decision("fixed", candidates, psp, 1.0, "always " + psp);
    }

    public static SimRouter.Factory factory(String psp) {
        return (ids, rngs) -> new FixedPspRouter(ids, psp);
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis) {
        return decision;
    }
}
