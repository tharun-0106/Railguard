package io.railguard.ope.log;

import java.util.Objects;

/**
 * A log record as a snapshot taken at {@code snapshotAt} shows it.
 *
 * @param record     the decision and what was eventually learned
 * @param snapshotAt the snapshot time, epoch ms
 * @param censoring  observed reward, or pending at cutoff
 */
public record LoggedRow(LogRecord record, long snapshotAt, Censoring censoring) {

    public LoggedRow {
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(censoring, "censoring");
    }

    public boolean observed() {
        return censoring instanceof Censoring.Observed;
    }

    /** The observed reward; 0 for a row pending at cutoff. */
    public int reward() {
        return censoring instanceof Censoring.Observed(int r) ? r : 0;
    }

    /**
     * Time from the indeterminate response to the snapshot: the longest the row could have waited to
     * be observed. 0 for a final response.
     */
    public long censoringAgeMillis() {
        return record.response().indeterminate() ? snapshotAt - record.respondedAt() : 0;
    }
}
