package io.railguard.loadtest;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * The rate ladder: an unmeasured warm-up at the first level's rate (JIT, connection pools), then one
 * block per level, each a ramp, a measured hold at the level's rate, then a quiet gap so in-flight
 * requests and delayed webhooks drain before the next level. Only requests that start inside a hold
 * are measured; the rest are warm-up.
 *
 * @param levels intents per second of each level, in order
 */
record LoadProfile(List<Integer> levels, Duration warmUp, Duration ramp, Duration hold, Duration gap) {

    /** Phase of a request that starts outside every hold. */
    static final int WARM_UP = -1;

    /**
     * Roughly geometric (×1.25–1.5) so the knee is found within ~25% wherever it is; the ladder stops at
     * the first level that misses the SLO, so a slow machine does not pay for the high levels.
     */
    static final List<Integer> DEFAULT_LEVELS = List.of(10, 15, 20, 30, 40, 50, 60, 80, 100, 150, 200, 300, 400,
            600, 800, 1000, 1500, 2000);

    LoadProfile {
        levels = List.copyOf(levels);
        if (levels.isEmpty() || levels.stream().anyMatch(l -> l <= 0)) {
            throw new IllegalArgumentException("levels must be positive and non-empty: " + levels);
        }
        Objects.requireNonNull(warmUp, "warmUp");
        Objects.requireNonNull(ramp, "ramp");
        Objects.requireNonNull(gap, "gap");
        if (warmUp.isNegative() || ramp.isNegative() || gap.isNegative() || hold.isNegative() || hold.isZero()) {
            throw new IllegalArgumentException("warm-up, ramp and gap must be >= 0 and hold > 0");
        }
    }

    /**
     * {@code -Dlevels=10,20 -DwarmUpSeconds=30 -DrampSeconds=10 -DholdSeconds=60 -DgapSeconds=15}, defaults
     * as shown.
     */
    static LoadProfile fromSystemProperties() {
        String levels = System.getProperty("levels");
        List<Integer> parsed = levels == null || levels.isBlank() ? DEFAULT_LEVELS
                : Arrays.stream(levels.split(",")).map(String::trim).map(Integer::parseInt).toList();
        return new LoadProfile(parsed, seconds("warmUpSeconds", 30), seconds("rampSeconds", 10),
                seconds("holdSeconds", 60), seconds("gapSeconds", 15));
    }

    private static Duration seconds(String property, long fallback) {
        return Duration.ofSeconds(Long.getLong(property, fallback));
    }

    int size() {
        return levels.size();
    }

    int rate(int level) {
        return levels.get(level);
    }

    long blockMillis() {
        return ramp.toMillis() + hold.toMillis() + gap.toMillis();
    }

    long totalMillis() {
        return warmUp.toMillis() + blockMillis() * levels.size();
    }

    /** Offset of level {@code i}'s hold start from the simulation start. */
    long holdStartMillis(int level) {
        return warmUp.toMillis() + level * blockMillis() + ramp.toMillis();
    }

    /** The level whose hold contains {@code elapsedMillis} (from the simulation start), or {@link #WARM_UP}. */
    int phaseAt(long elapsedMillis) {
        long t = elapsedMillis - warmUp.toMillis();
        if (t < 0) {
            return WARM_UP;
        }
        int block = (int) (t / blockMillis());
        if (block >= levels.size()) {
            return WARM_UP;
        }
        long inBlock = t - block * blockMillis();
        return inBlock >= ramp.toMillis() && inBlock < ramp.toMillis() + hold.toMillis() ? block : WARM_UP;
    }

    /**
     * The block (ramp, hold and gap of one level) containing {@code elapsedMillis}, capped at the last;
     * the warm-up counts as block 0.
     */
    int blockAt(long elapsedMillis) {
        long t = elapsedMillis - warmUp.toMillis();
        if (t < 0) {
            return 0;
        }
        return (int) Math.min(levels.size() - 1, t / blockMillis());
    }
}
