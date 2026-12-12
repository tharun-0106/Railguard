package io.railguard.core.health;

import io.railguard.core.routing.ObservedOutcome;

/**
 * Outage detector (DESIGN §8.5): turns observed outcomes into a health state per PSP and per (PSP,
 * bank). It sees only what the router observes (CLAUDE.md rule 6). States change only when an
 * observation arrives. Not thread-safe; observations come in time order.
 */
public interface HealthDetector {

    /** Every outcome the router observes, as delivered to the routing policy. */
    void observe(ObservedOutcome outcome);

    /** The worse of the PSP's own state and its (PSP, bank) state; HEALTHY for unknown PSPs and banks. */
    HealthState state(String psp, String bank);

    /**
     * Whether an unhealthy PSP may receive probe traffic for {@code bank} at {@code nowMillis}: every
     * key that is DOWN has been down for at least the cool-down. True for healthy and degraded paths.
     */
    boolean probeable(String psp, String bank, long nowMillis);

    /**
     * How strongly the detector suspects the path, in [0, 1]: its alarm statistic for the PSP or the
     * (PSP, bank) key, whichever is larger, relative to the DEGRADED threshold and capped at 1; 0 for
     * unknown PSPs. The status-check allocator uses it to value checks (DESIGN §8.4).
     */
    double suspicion(String psp, String bank);
}
