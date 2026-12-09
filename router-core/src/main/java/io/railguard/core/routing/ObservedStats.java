package io.railguard.core.routing;

/**
 * Exponentially decayed success and failure counts for a fixed number of keys, built only from
 * observed outcomes: an observation made {@code d} ms ago weighs {@code 2^(-d / halfLife)}.
 *
 * <p>Counts are stored scaled to a common reference time, so recording an observation and reading
 * every key at one instant each cost one exponential, not one per key. The reference moves forward
 * (rescaling every key) before the scale could overflow. Uses {@link StrictMath} so results are
 * identical on every platform. Not thread-safe; observations must arrive in time order.
 */
public final class ObservedStats {

    /** Rebase once weights reach 2^REBASE_HALF_LIVES, far below double overflow. */
    private static final double REBASE_HALF_LIVES = 512;

    private final double halfLifeMillis;
    private final double[] successes;
    private final double[] failures;
    private long reference = Long.MIN_VALUE;
    private long lastRecordAt = Long.MIN_VALUE;
    private double lastRecordWeight;
    private long lastReadAt = Long.MIN_VALUE;
    private double lastReadScale;

    public ObservedStats(int keys, double halfLifeMillis) {
        if (keys <= 0) {
            throw new IllegalArgumentException("keys must be positive: " + keys);
        }
        if (!(halfLifeMillis > 0) || Double.isInfinite(halfLifeMillis)) {
            throw new IllegalArgumentException("halfLifeMillis must be positive and finite: " + halfLifeMillis);
        }
        this.halfLifeMillis = halfLifeMillis;
        successes = new double[keys];
        failures = new double[keys];
    }

    /** Adds one observation at {@code timeMillis}. */
    public void record(int key, long timeMillis, boolean success) {
        if (reference == Long.MIN_VALUE) {
            reference = timeMillis;
        }
        if ((timeMillis - reference) / halfLifeMillis > REBASE_HALF_LIVES) {
            rebase(timeMillis);
        }
        if (timeMillis != lastRecordAt) {
            lastRecordAt = timeMillis;
            lastRecordWeight = StrictMath.pow(2.0, (timeMillis - reference) / halfLifeMillis);
        }
        if (success) {
            successes[key] += lastRecordWeight;
        } else {
            failures[key] += lastRecordWeight;
        }
    }

    /** Decayed successes as of {@code nowMillis}. */
    public double successes(int key, long nowMillis) {
        return successes[key] == 0 ? 0 : successes[key] * scale(nowMillis);
    }

    /** Decayed failures as of {@code nowMillis}. */
    public double failures(int key, long nowMillis) {
        return failures[key] == 0 ? 0 : failures[key] * scale(nowMillis);
    }

    private double scale(long nowMillis) {
        if (nowMillis != lastReadAt) { // the scale depends only on time and the reference
            lastReadAt = nowMillis;
            lastReadScale = StrictMath.pow(2.0, -(nowMillis - reference) / halfLifeMillis);
        }
        return lastReadScale;
    }

    private void rebase(long newReference) {
        double f = StrictMath.pow(2.0, -(newReference - reference) / halfLifeMillis);
        for (int k = 0; k < successes.length; k++) {
            successes[k] *= f;
            failures[k] *= f;
        }
        reference = newReference;
        lastRecordAt = Long.MIN_VALUE;
        lastReadAt = Long.MIN_VALUE;
    }
}
