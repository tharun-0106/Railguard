package io.railguard.core.cascade;

/**
 * When an intent may cascade to another PSP (DESIGN §8.6): only after a technical decline, to a PSP
 * not tried yet for the intent, while it has made fewer than {@code maxAttempts} attempts and the
 * technical decline arrived within {@code userBudgetMillis} of the intent's first attempt.
 *
 * @param maxAttempts      attempts per intent, first one included (1 disables cascading)
 * @param userBudgetMillis how long after the first attempt a user still waits for a cascade
 */
public record CascadeRules(int maxAttempts, long userBudgetMillis) {

    public CascadeRules {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1: " + maxAttempts);
        }
        if (userBudgetMillis < 0) {
            throw new IllegalArgumentException("userBudgetMillis must be non-negative: " + userBudgetMillis);
        }
    }

    /** Fixed before any run, not tuned: 2 attempts, 60 s user budget. */
    public static CascadeRules defaults() {
        return new CascadeRules(2, 60_000);
    }
}
