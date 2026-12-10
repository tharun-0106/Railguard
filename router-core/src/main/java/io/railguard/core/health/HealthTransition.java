package io.railguard.core.health;

import java.util.Objects;

/**
 * A change of health of one detector key: a PSP ({@code bank} null) or a (PSP, bank) path.
 *
 * @param timeMillis when it changed (the time of the observation that caused it)
 * @param psp        the PSP
 * @param bank       the payer bank, or null for the PSP-level key
 * @param from       state before
 * @param to         state after
 * @param statistic  the alarm CUSUM statistic at the change (log-likelihood-ratio units)
 */
public record HealthTransition(long timeMillis, String psp, String bank, HealthState from, HealthState to,
        double statistic) {

    public HealthTransition {
        Objects.requireNonNull(psp, "psp");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (from == to) {
            throw new IllegalArgumentException("a transition changes the state: " + from);
        }
    }

    /** Whether the key went from healthy to an alarm state. */
    public boolean isAlarm() {
        return from == HealthState.HEALTHY;
    }
}
