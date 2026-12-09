package io.railguard.sim.world;

import io.railguard.core.payment.PaymentContext;
import io.railguard.core.routing.Decision;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Picks a PSP uniformly at random, propensity 1/n. Used for calibration runs, not a routing
 * baseline. Never cascades and never checks status.
 */
public final class UniformRouter implements SimRouter {

    private final List<String> pspIds;
    private final List<Decision.Candidate> candidates;
    private final RandomGenerator rng;

    public UniformRouter(List<String> pspIds, RandomGenerator rng) {
        if (pspIds.isEmpty()) {
            throw new IllegalArgumentException("at least one PSP is required");
        }
        this.pspIds = List.copyOf(pspIds);
        double score = 1.0 / pspIds.size();
        this.candidates = pspIds.stream().map(id -> new Decision.Candidate(id, score)).toList();
        this.rng = rng;
    }

    public static SimRouter.Factory factory() {
        return (ids, rngs) -> new UniformRouter(ids, rngs.stream("selector.uniform"));
    }

    @Override
    public Decision route(PaymentContext context, long nowMillis) {
        String psp = pspIds.get(rng.nextInt(pspIds.size()));
        return new Decision("uniform", candidates, psp, 1.0 / pspIds.size(), "uniform random");
    }
}
