package io.railguard.sim.metrics;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Evaluation-only record of a run, fed by the world: what happened to every intent (by ground truth)
 * and when the router learned the final outcome of every indeterminate attempt. Routers never get a
 * reference to it (invariant R8; see {@code RouterIsolationTest}); experiments read it after the run.
 *
 * <p>Intents are aggregated per (arrival minute, method, bank): arrivals, intents that eventually
 * moved money (any attempt's true outcome is success) and their GMV in paise. Indeterminate attempts
 * are kept in creation order with the time the router first learned their final outcome (webhook or
 * status check), or {@link #UNKNOWN}. Attempts, cascaded intents and PSP fees (charged per attempt)
 * are totals. Not thread-safe; one per run.
 */
public final class RunMetrics {

    /** {@link #knownAt(int)} for an attempt whose final outcome the router never learned during the run. */
    public static final long UNKNOWN = -1;

    private final long startMillis;
    private final int minutes;
    private final int methods;
    private final int banks;
    private final long[] intents;
    private final long[] successes;
    private final long[] gmvPaise;

    // per intent (index = intent id): cell of its arrival, and whether it already counted as a success
    private int[] intentCell = new int[1 << 16];
    private boolean[] intentSucceeded = new boolean[1 << 16];

    // indeterminate attempts in the order they responded
    private long[] indeterminateCreated = new long[1 << 12];
    private long[] indeterminateKnown = new long[1 << 12];
    private int indeterminate;
    private final Map<Long, Integer> indeterminateIndex = new HashMap<>(); // lookup only

    private long statusChecks;
    private long attempts;
    private long cascadedIntents;
    private long feesPaise;
    private long cutoffMillis = Long.MIN_VALUE;
    private int[] peakCallsPerSecond = new int[0];
    private long[] callsPerBank = new long[0];
    private long[] refusedPerBank = new long[0];

    /**
     * @param startMillis start of the arrival window
     * @param minutes     arrival-window length in minutes
     */
    public RunMetrics(long startMillis, int minutes, int methods, int banks) {
        if (minutes <= 0 || methods <= 0 || banks <= 0) {
            throw new IllegalArgumentException("minutes, methods and banks must be positive");
        }
        this.startMillis = startMillis;
        this.minutes = minutes;
        this.methods = methods;
        this.banks = banks;
        int cells = minutes * methods * banks;
        intents = new long[cells];
        successes = new long[cells];
        gmvPaise = new long[cells];
    }

    // --- fed by the world ---

    public void intentArrived(long intentId, long timeMillis, int method, int bank) {
        int minute = (int) Math.min(minutes - 1, Math.max(0, Math.floorDiv(timeMillis - startMillis, 60_000L)));
        int cell = (minute * methods + method) * banks + bank;
        ensureIntent(intentId);
        intentCell[(int) intentId] = cell;
        intents[cell]++;
    }

    /** An attempt of the intent truly succeeds (ground truth). Counted once per intent. */
    public void intentSucceeds(long intentId, long amountPaise) {
        int i = (int) intentId;
        if (intentSucceeded[i]) {
            return;
        }
        intentSucceeded[i] = true;
        successes[intentCell[i]]++;
        gmvPaise[intentCell[i]] += amountPaise;
    }

    /**
     * An attempt was started and the PSP charges {@code feePaise} for it (fees are per attempt).
     *
     * @param attemptNumber 1 for the intent's first attempt; 2 counts the intent as cascaded
     */
    public void attemptStarted(int attemptNumber, long feePaise) {
        attempts++;
        feesPaise += feePaise;
        if (attemptNumber == 2) {
            cascadedIntents++;
        }
    }

    /** An attempt answered pending or timed out. */
    public void attemptIndeterminate(long attemptId, long createdAt) {
        if (indeterminate == indeterminateCreated.length) {
            indeterminateCreated = Arrays.copyOf(indeterminateCreated, 2 * indeterminate);
            indeterminateKnown = Arrays.copyOf(indeterminateKnown, 2 * indeterminate);
        }
        indeterminateCreated[indeterminate] = createdAt;
        indeterminateKnown[indeterminate] = UNKNOWN;
        indeterminateIndex.put(attemptId, indeterminate);
        indeterminate++;
    }

    /** The router learned an indeterminate attempt's final outcome (only the first time counts). */
    public void finalOutcomeLearned(long attemptId, long timeMillis) {
        Integer i = indeterminateIndex.remove(attemptId);
        if (i != null) {
            indeterminateKnown[i] = timeMillis;
        }
    }

    public void statusCheck() {
        statusChecks++;
    }

    /** The run is over: when it stopped and the status API's per-bank counters. */
    public void finish(long cutoff, int[] peakPerSecond, long[] calls, long[] refused) {
        this.cutoffMillis = cutoff;
        this.peakCallsPerSecond = peakPerSecond.clone();
        this.callsPerBank = calls.clone();
        this.refusedPerBank = refused.clone();
    }

    // --- read after the run ---

    public long startMillis() {
        return startMillis;
    }

    public int minutes() {
        return minutes;
    }

    public int methods() {
        return methods;
    }

    public int banks() {
        return banks;
    }

    public long intents(int minute, int method, int bank) {
        return intents[(minute * methods + method) * banks + bank];
    }

    public long successes(int minute, int method, int bank) {
        return successes[(minute * methods + method) * banks + bank];
    }

    public long gmvPaise(int minute, int method, int bank) {
        return gmvPaise[(minute * methods + method) * banks + bank];
    }

    /** Indeterminate attempts, in response order. */
    public int indeterminateAttempts() {
        return indeterminate;
    }

    public long createdAt(int i) {
        return indeterminateCreated[i];
    }

    /** When the router learned attempt {@code i}'s final outcome, or {@link #UNKNOWN}. */
    public long knownAt(int i) {
        return indeterminateKnown[i];
    }

    public long statusChecks() {
        return statusChecks;
    }

    /** Attempts started, first attempts and cascades. */
    public long attempts() {
        return attempts;
    }

    /** Intents that made a second attempt. */
    public long cascadedIntents() {
        return cascadedIntents;
    }

    /** PSP fees for every attempt started, in paise. */
    public long feesPaise() {
        return feesPaise;
    }

    /** Time the run stopped; nothing after it was observed. */
    public long cutoffMillis() {
        return cutoffMillis;
    }

    public int peakCallsPerSecond(int bank) {
        return peakCallsPerSecond[bank];
    }

    public long calls(int bank) {
        return callsPerBank[bank];
    }

    public long refused(int bank) {
        return refusedPerBank[bank];
    }

    /** Equal when every recorded figure is equal (runs are compared for determinism). */
    @Override
    public boolean equals(Object o) {
        return o instanceof RunMetrics r && startMillis == r.startMillis && minutes == r.minutes
                && methods == r.methods && banks == r.banks && statusChecks == r.statusChecks
                && cutoffMillis == r.cutoffMillis && indeterminate == r.indeterminate && attempts == r.attempts
                && cascadedIntents == r.cascadedIntents && feesPaise == r.feesPaise
                && Arrays.equals(intents, r.intents) && Arrays.equals(successes, r.successes)
                && Arrays.equals(gmvPaise, r.gmvPaise)
                && Arrays.equals(indeterminateCreated, 0, indeterminate, r.indeterminateCreated, 0, indeterminate)
                && Arrays.equals(indeterminateKnown, 0, indeterminate, r.indeterminateKnown, 0, indeterminate)
                && Arrays.equals(peakCallsPerSecond, r.peakCallsPerSecond) && Arrays.equals(callsPerBank, r.callsPerBank)
                && Arrays.equals(refusedPerBank, r.refusedPerBank);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(successes) + Long.hashCode(statusChecks) + indeterminate;
    }

    @Override
    public String toString() {
        return "RunMetrics[" + minutes + " min, " + indeterminate + " indeterminate attempts, " + statusChecks
                + " status checks]";
    }

    private void ensureIntent(long id) {
        if (id <= 0 || id > Integer.MAX_VALUE - 8) {
            throw new IllegalArgumentException("intent id out of range: " + id);
        }
        if (id >= intentCell.length) {
            int size = (int) Math.min(Integer.MAX_VALUE - 8, Math.max(id + 1, 2L * intentCell.length));
            intentCell = Arrays.copyOf(intentCell, size);
            intentSucceeded = Arrays.copyOf(intentSucceeded, size);
        }
    }
}
