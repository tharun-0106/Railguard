package io.railguard.loadtest;

import java.util.concurrent.atomic.LongAdder;
import org.HdrHistogram.Histogram;

/**
 * Client-side latency per (level, endpoint): an HdrHistogram in microseconds (3 significant digits, up
 * to 120 s) and OK / error counts. Requests that start outside a hold go to a warm-up cell that is
 * kept but not reported. Thread-safe: Gatling records from several event-loop threads.
 */
final class LatencyRecorder {

    enum Endpoint {
        ROUTE, OUTCOME, WEBHOOK
    }

    /**
     * Latency and error figures of one cell, in microseconds.
     *
     * @param count  requests that finished, OK or not
     * @param errors requests that got no 2xx answer (error status, timeout or connection failure)
     */
    record Stats(long count, long errors, long p50, long p99, long p999, long max) {

        static final Stats EMPTY = new Stats(0, 0, 0, 0, 0, 0);
    }

    private static final long HIGHEST_MICROS = 120_000_000L;

    private final Cell[][] cells; // [level + 1][endpoint]; row 0 is warm-up
    private final LongAdder[][] completedOk; // same shape, by the phase the request finished in

    LatencyRecorder(int levels) {
        cells = new Cell[levels + 1][Endpoint.values().length];
        completedOk = new LongAdder[levels + 1][Endpoint.values().length];
        for (int l = 0; l < cells.length; l++) {
            for (int e = 0; e < cells[l].length; e++) {
                cells[l][e] = new Cell();
                completedOk[l][e] = new LongAdder();
            }
        }
    }

    /**
     * Records one finished request: its latency under the phase it started in ({@code level}), and, if
     * OK, one completion under the phase it finished in ({@code finishedIn}). Phases are hold indexes or
     * {@link LoadProfile#WARM_UP}. Completions per hold measure what the router got through, which falls
     * behind the offered rate once requests queue, even before any of them times out.
     */
    void record(int level, int finishedIn, Endpoint endpoint, long micros, boolean ok) {
        cells[level + 1][endpoint.ordinal()].record(Math.max(0, Math.min(micros, HIGHEST_MICROS)), ok);
        if (ok) {
            completedOk[finishedIn + 1][endpoint.ordinal()].increment();
        }
    }

    /** OK requests of {@code endpoint} that finished inside hold {@code level}, whenever they started. */
    long completedOk(int level, Endpoint endpoint) {
        return completedOk[level + 1][endpoint.ordinal()].sum();
    }

    Stats stats(int level, Endpoint endpoint) {
        return cells[level + 1][endpoint.ordinal()].stats();
    }

    /** All endpoints of a level together (for request totals and the error rate). */
    Stats total(int level) {
        long count = 0;
        long errors = 0;
        for (Endpoint e : Endpoint.values()) {
            Stats s = stats(level, e);
            count += s.count();
            errors += s.errors();
        }
        return new Stats(count, errors, 0, 0, 0, 0);
    }

    private static final class Cell {
        private final Histogram histogram = new Histogram(1, HIGHEST_MICROS, 3);
        private long errors;

        synchronized void record(long micros, boolean ok) {
            histogram.recordValue(Math.max(1, micros));
            if (!ok) {
                errors++;
            }
        }

        synchronized Stats stats() {
            long count = histogram.getTotalCount();
            if (count == 0) {
                return Stats.EMPTY;
            }
            return new Stats(count, errors, histogram.getValueAtPercentile(50), histogram.getValueAtPercentile(99),
                    histogram.getValueAtPercentile(99.9), histogram.getMaxValue());
        }
    }
}
