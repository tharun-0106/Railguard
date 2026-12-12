package io.railguard.ope.log;

import io.railguard.core.outcome.Outcome;
import java.util.ArrayList;
import java.util.List;

/**
 * Cuts a decision log at a snapshot time {@code T}: what an analyst extracting the log at {@code T}
 * would see (DESIGN §9). Records decided after {@code T} are left out; a record whose final outcome
 * was learned by {@code T} is observed, any other is pending at cutoff with its age.
 */
public final class LogSnapshot {

    private LogSnapshot() {}

    /**
     * @param records the records to cut, in any order; the output keeps it
     * @param t       the snapshot time, epoch ms
     * @throws IllegalArgumentException if a record decided by {@code t} had no PSP response by
     *                                  {@code t}: the caller must cut late enough after its window
     */
    public static List<LoggedRow> cut(Iterable<LogRecord> records, long t) {
        List<LoggedRow> rows = new ArrayList<>();
        for (LogRecord r : records) {
            if (r.decidedAt() > t) {
                continue;
            }
            if (r.respondedAt() > t) {
                throw new IllegalArgumentException("attempt " + r.attemptId() + " has no response by the snapshot "
                        + t + "; cut later after the window");
            }
            Censoring c = r.knownBy(t)
                    ? new Censoring.Observed(r.outcome() instanceof Outcome.Success ? 1 : 0)
                    : new Censoring.PendingAtCutoff(r.response().survivalKind(), t - r.respondedAt());
            rows.add(new LoggedRow(r, t, c));
        }
        return rows;
    }
}
