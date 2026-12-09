package io.railguard.core.status;

/**
 * Status-check limits (DESIGN §7): NPCI rules from public reporting of OC-215 plus per-bank budgets
 * derived from each bank's status-API capacity. Configurable; the defaults in scenario files are
 * 90 s, 3 checks per 2 hours, a token bucket at 50% of capacity with a 2-second burst, and a peak-hour
 * cap on non-customer-initiated checks at 25% of capacity.
 *
 * <p>Interpretation used everywhere (gate and auditor):
 * <ul>
 *   <li>No check of an attempt earlier than {@code minDelayMs} after the attempt was created.</li>
 *   <li>At most {@code maxChecksPerAttempt} checks of one attempt in any sliding window of
 *       {@code windowMs}. Customer-initiated checks count.</li>
 *   <li>Inside peak windows, at most {@link BankBudget#peakNonCustomerPerSecond()} non-customer-initiated
 *       checks per bank per one-second window of time ({@code floor(t / 1000)}).</li>
 *   <li>Every check, customer-initiated or not, takes a token from the bank's bucket.</li>
 * </ul>
 *
 * @param minDelayMs              earliest check after the attempt was created
 * @param maxChecksPerAttempt     checks allowed per attempt within {@code windowMs}
 * @param windowMs                sliding window for {@code maxChecksPerAttempt}
 * @param tokenRateFraction       bucket refill rate as a fraction of the bank's status-API capacity
 * @param burstSeconds            bucket size, in seconds of refill
 * @param peakNonCustomerFraction peak-hour cap on non-customer checks as a fraction of capacity
 */
public record StatusCheckLimits(
        long minDelayMs, int maxChecksPerAttempt, long windowMs, double tokenRateFraction, int burstSeconds,
        double peakNonCustomerFraction) {

    public StatusCheckLimits {
        if (minDelayMs < 0) {
            throw new IllegalArgumentException("minDelayMs must be non-negative: " + minDelayMs);
        }
        if (maxChecksPerAttempt <= 0) {
            throw new IllegalArgumentException("maxChecksPerAttempt must be positive: " + maxChecksPerAttempt);
        }
        if (windowMs <= 0) {
            throw new IllegalArgumentException("windowMs must be positive: " + windowMs);
        }
        fraction("tokenRateFraction", tokenRateFraction);
        if (burstSeconds <= 0) {
            throw new IllegalArgumentException("burstSeconds must be positive: " + burstSeconds);
        }
        fraction("peakNonCustomerFraction", peakNonCustomerFraction);
    }

    /**
     * Per-bank budget. Token amounts are integers in micro-tokens (1 token = 1,000,000), so the bucket
     * refills by exactly {@code refillPerMs} micro-tokens per millisecond with no rounding drift.
     *
     * @param refillPerMs              micro-tokens added per millisecond (= tokens per second × 1000)
     * @param capacityMicros           bucket size in micro-tokens
     * @param peakNonCustomerPerSecond non-customer checks allowed per one-second window in peak hours
     */
    public record BankBudget(long refillPerMs, long capacityMicros, int peakNonCustomerPerSecond) {

        public static final long MICROS_PER_TOKEN = 1_000_000L;

        /** Bucket refill rate in tokens per second. */
        public double tokensPerSecond() {
            return refillPerMs / 1000.0;
        }
    }

    /** Budget for a bank whose status API absorbs {@code capacityPerSecond} calls per second. */
    public BankBudget budgetFor(int capacityPerSecond) {
        if (capacityPerSecond <= 0) {
            throw new IllegalArgumentException("capacityPerSecond must be positive: " + capacityPerSecond);
        }
        long refillPerMs = Math.max(1, Math.round(tokenRateFraction * capacityPerSecond * 1000.0));
        long capacityMicros = Math.max(BankBudget.MICROS_PER_TOKEN, refillPerMs * 1000L * burstSeconds);
        // The tolerance keeps e.g. 0.35 x 20 (= 6.999... in binary) at 7.
        int peak = Math.max(1, (int) Math.floor(peakNonCustomerFraction * capacityPerSecond + 1e-9));
        return new BankBudget(refillPerMs, capacityMicros, peak);
    }

    private static void fraction(String field, double value) {
        if (!(value > 0 && value <= 1)) {
            throw new IllegalArgumentException(field + " must be in (0, 1]: " + value);
        }
    }
}
