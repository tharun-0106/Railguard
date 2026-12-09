package io.railguard.sim.world;

import io.railguard.core.payment.PaymentContext;
import java.util.List;
import java.util.random.RandomGenerator;

/** Picks a PSP uniformly at random. Used for calibration runs, not a routing baseline. */
public final class UniformPspSelector implements PspSelector {

    private final List<String> pspIds;
    private final RandomGenerator rng;

    public UniformPspSelector(List<String> pspIds, RandomGenerator rng) {
        if (pspIds.isEmpty()) {
            throw new IllegalArgumentException("at least one PSP is required");
        }
        this.pspIds = List.copyOf(pspIds);
        this.rng = rng;
    }

    public static PspSelector.Factory factory() {
        return (ids, rngs) -> new UniformPspSelector(ids, rngs.stream("selector.uniform"));
    }

    @Override
    public String choose(PaymentContext context) {
        return pspIds.get(rng.nextInt(pspIds.size()));
    }
}
