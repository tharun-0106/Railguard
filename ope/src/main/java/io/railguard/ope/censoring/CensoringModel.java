package io.railguard.ope.censoring;

import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import io.railguard.ope.log.LogRecord;
import io.railguard.ope.log.LoggedRow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Censoring model learned from the log alone (DESIGN §9): the router's own resolution life table
 * ({@link ResolutionSurvival}, DESIGN §8.2) fed with the log's indeterminate responses and the times
 * their outcomes were learned, as far as a snapshot shows them. It gives, per (PSP, bank, kind):
 *
 * <ul>
 *   <li>q(a), the probability that a row still pending at age a eventually succeeds;</li>
 *   <li>the probability that a row was observed by its censoring age C <em>given its outcome</em>:
 *       for a success (q(0) − S(C)·q(C)) / q(0), otherwise ((1 − q(0)) − S(C)·(1 − q(C))) / (1 − q(0)).
 *       Conditioning on the outcome matters: when failures resolve more slowly than successes, the
 *       rows observed early are mostly successes, and a weight that ignored the outcome would
 *       reproduce the naive drop-pending bias.</li>
 * </ul>
 *
 * <p>Observe probabilities are floored at {@link #MIN_OBSERVE_PROBABILITY} (weight truncation, fixed
 * before any run). Snapshots must be taken in non-decreasing time order with {@link #advanceTo(long)};
 * queries answer for the current snapshot. Deterministic; not thread-safe.
 */
public final class CensoringModel implements CensoringWeights {

    /** Floor on an observe probability, so no row's inverse weight exceeds 20. */
    public static final double MIN_OBSERVE_PROBABILITY = 0.05;

    private record Event(long time, int order, long attemptId, LogRecord record) {}

    private final ResolutionSurvival survival;
    private final List<Event> events;
    private int next;
    private long now = Long.MIN_VALUE;

    /**
     * @param psps   PSP ids the router knows
     * @param banks  payer bank ids the router knows
     * @param config life-table settings (DESIGN §8.2 defaults in the experiments)
     * @param log    the whole decision log, any order
     */
    public CensoringModel(List<String> psps, List<String> banks, ResolutionSurvival.Config config,
            List<LogRecord> log) {
        survival = new ResolutionSurvival(psps, banks, Objects.requireNonNull(config, "config"));
        List<Event> e = new ArrayList<>();
        for (LogRecord r : log) {
            if (!r.response().indeterminate()) {
                continue;
            }
            e.add(new Event(r.respondedAt(), 0, r.attemptId(), r));
            if (r.knownAt() != LogRecord.NEVER) {
                e.add(new Event(r.knownAt(), 1, r.attemptId(), r));
            }
        }
        e.sort(Comparator.comparingLong(Event::time).thenComparingInt(Event::order)
                .thenComparingLong(Event::attemptId));
        events = e;
    }

    /** Feeds every start and resolution up to and including {@code t} and refreshes the estimates. */
    public void advanceTo(long t) {
        if (t < now) {
            throw new IllegalArgumentException("snapshots must not go back in time: " + t + " < " + now);
        }
        while (next < events.size() && events.get(next).time() <= t) {
            Event ev = events.get(next++);
            LogRecord r = ev.record();
            if (ev.order() == 0) {
                survival.start(r.attemptId(), r.chosen(), r.context().bank(), r.response().survivalKind(), ev.time());
            } else {
                survival.resolve(r.attemptId(), r.outcome(), ev.time());
            }
        }
        survival.update(t);
        now = t;
    }

    /** The current snapshot time. */
    public long time() {
        return now;
    }

    @Override
    public double observeProbability(LoggedRow row) {
        check(row);
        if (!row.observed()) {
            throw new IllegalArgumentException("row is pending at cutoff");
        }
        LogRecord r = row.record();
        if (!r.response().indeterminate()) {
            return 1.0;
        }
        Kind kind = r.response().survivalKind();
        String psp = r.chosen();
        String bank = r.context().bank();
        long age = row.censoringAgeMillis();
        double s = survival.survival(psp, bank, kind, age);
        double q0 = survival.eventualSuccess(psp, bank, kind, 0);
        double qc = survival.eventualSuccess(psp, bank, kind, age);
        double g = row.reward() == 1
                ? (q0 - s * qc) / q0
                : ((1 - q0) - s * (1 - qc)) / (1 - q0);
        if (Double.isNaN(g)) {
            g = MIN_OBSERVE_PROBABILITY;
        }
        return Math.min(1.0, Math.max(MIN_OBSERVE_PROBABILITY, g));
    }

    @Override
    public double eventualSuccess(LoggedRow row) {
        check(row);
        if (row.observed()) {
            throw new IllegalArgumentException("row is observed");
        }
        LogRecord r = row.record();
        return survival.eventualSuccess(r.chosen(), r.context().bank(), r.response().survivalKind(),
                row.censoringAgeMillis());
    }

    private void check(LoggedRow row) {
        if (row.snapshotAt() != now) {
            throw new IllegalArgumentException("row is from snapshot " + row.snapshotAt() + ", model is at " + now);
        }
    }
}
