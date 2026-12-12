package io.railguard.core.cascade;

/**
 * Idempotency key of one attempt of a payment intent (DESIGN §8.6): a pure function of the intent id
 * and the attempt number, so a repeated submission of the same attempt carries the same key and a PSP
 * can deduplicate it, while every attempt of an intent has its own key.
 *
 * @param intentId      payment intent id
 * @param attemptNumber 1 for the first attempt, 2 for the first cascade, and so on
 */
public record AttemptKey(long intentId, int attemptNumber) {

    public AttemptKey {
        if (attemptNumber < 1) {
            throw new IllegalArgumentException("attemptNumber must be at least 1: " + attemptNumber);
        }
    }

    /** The key as sent to a PSP: {@code <intentId>-<attemptNumber>}. */
    public String value() {
        return intentId + "-" + attemptNumber;
    }

    @Override
    public String toString() {
        return value();
    }
}
