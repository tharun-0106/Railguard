package io.railguard.sim.world;

import io.railguard.core.payment.PaymentContext;
import io.railguard.core.routing.Decision;
import io.railguard.sim.engine.Rngs;
import java.util.List;

/**
 * A router plugged into the simulated world. It sees only what a real router sees: the payment
 * context when it routes, and {@link Observation}s (responses, webhooks, status-check results). It
 * acts through {@link RouterActions}. The world enforces none of the invariants; the auditor checks
 * them, so a faulty router is reported rather than silently corrected.
 */
public interface SimRouter {

    /** Chooses the PSP for an attempt (first attempt or cascade) at simulated time {@code nowMillis}, and records why. */
    Decision route(PaymentContext context, long nowMillis);

    /** Called for every observation, in simulated-time order. The default does nothing. */
    default void onObservation(Observation observation, RouterActions actions) {}

    /** Builds a router for a run, drawing any randomness from the run's {@link Rngs}. */
    @FunctionalInterface
    interface Factory {
        SimRouter create(List<String> pspIds, Rngs rngs);
    }
}
