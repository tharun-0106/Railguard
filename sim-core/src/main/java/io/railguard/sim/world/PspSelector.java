package io.railguard.sim.world;

import io.railguard.core.payment.PaymentContext;
import io.railguard.sim.engine.Rngs;
import java.util.List;

/** Chooses the PSP for an attempt. Routing policies plug in here; they see only the context. */
@FunctionalInterface
public interface PspSelector {

    /** Returns the id of one of the world's PSPs. */
    String choose(PaymentContext context);

    /** Builds a selector for a run, drawing any randomness from the run's {@link Rngs}. */
    @FunctionalInterface
    interface Factory {
        PspSelector create(List<String> pspIds, Rngs rngs);
    }
}
