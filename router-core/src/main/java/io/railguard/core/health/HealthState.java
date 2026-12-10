package io.railguard.core.health;

/** Health of a PSP or a (PSP, bank) path, from the outage detector (DESIGN §8.5). Ordered by severity. */
public enum HealthState {
    HEALTHY,
    DEGRADED,
    DOWN;

    /** The more severe of the two. */
    public HealthState worst(HealthState other) {
        return compareTo(other) >= 0 ? this : other;
    }
}
