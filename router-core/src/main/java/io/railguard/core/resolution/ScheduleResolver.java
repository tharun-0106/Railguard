package io.railguard.core.resolution;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.status.StatusCheckGate.CheckRequest;
import io.railguard.core.status.StatusCheckGate.Deferred;
import io.railguard.core.time.Scheduler;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;

/**
 * Baseline resolver (DESIGN §8.1): webhook first, then status checks on a fixed schedule after the
 * attempt was created — 90 s, about 10 min and about 60 min, the last two with seeded uniform jitter.
 * A check is skipped once the attempt is resolved. A check the gate defers is asked for again at the
 * gate's {@code notBefore}, so nothing is dropped. Within the default NPCI limits (3 checks per 2 h)
 * the schedule never asks for more than the cap.
 */
public final class ScheduleResolver implements PendingResolver {

    public static final String NAME = "schedule";

    /**
     * @param offsetsMillis check times after attempt creation, ascending
     * @param jitterMillis  half-width of the uniform jitter per check (0 = exact)
     */
    public record Schedule(long[] offsetsMillis, long[] jitterMillis) {
        public Schedule {
            offsetsMillis = offsetsMillis.clone();
            jitterMillis = jitterMillis.clone();
            if (offsetsMillis.length == 0 || offsetsMillis.length != jitterMillis.length) {
                throw new IllegalArgumentException("need one jitter per offset, at least one offset");
            }
            for (int i = 0; i < offsetsMillis.length; i++) {
                if (jitterMillis[i] < 0 || offsetsMillis[i] - jitterMillis[i] < 0) {
                    throw new IllegalArgumentException("offsets minus jitter must be non-negative");
                }
                if (i > 0 && offsetsMillis[i] - jitterMillis[i] <= offsetsMillis[i - 1] + jitterMillis[i - 1]) {
                    throw new IllegalArgumentException("jittered offsets must not overlap");
                }
            }
        }

        /** 90 s, 10 min ± 60 s, 60 min ± 5 min. */
        public static Schedule defaults() {
            return new Schedule(new long[] {90_000, 600_000, 3_600_000}, new long[] {0, 60_000, 300_000});
        }
    }

    private final StatusCheckGate gate;
    private final Scheduler scheduler;
    private final SplittableRandom jitter;
    private final Schedule schedule;
    // Unresolved attempts by id. Lookup only, never iterated.
    private final Map<Long, PendingAttempt> open = new HashMap<>();
    private long requested;

    public ScheduleResolver(StatusCheckGate gate, Scheduler scheduler, SplittableRandom jitter, Schedule schedule) {
        this.gate = Objects.requireNonNull(gate, "gate");
        if (gate.mode() != StatusCheckGate.Mode.ENFORCE) {
            throw new IllegalArgumentException("the schedule resolver runs behind an enforcing gate");
        }
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.jitter = Objects.requireNonNull(jitter, "jitter");
        this.schedule = Objects.requireNonNull(schedule, "schedule");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void onIndeterminate(PendingAttempt attempt, long nowMillis) {
        open.put(attempt.attemptId(), attempt);
        for (int i = 0; i < schedule.offsetsMillis().length; i++) {
            long j = schedule.jitterMillis()[i];
            long offset = schedule.offsetsMillis()[i] + (j == 0 ? 0 : jitter.nextLong(-j, j + 1));
            long due = Math.max(nowMillis, attempt.createdAt() + offset);
            long id = attempt.attemptId();
            scheduler.at(due, () -> fire(id, due));
        }
    }

    @Override
    public void onResolved(long attemptId, Outcome outcome, long nowMillis) {
        if (open.remove(attemptId) != null) {
            gate.forget(attemptId);
        }
    }

    /** Checks asked of the gate, including repeats after a deferral. */
    public long requested() {
        return requested;
    }

    private void fire(long attemptId, long now) {
        PendingAttempt a = open.get(attemptId);
        if (a == null) {
            return; // resolved meanwhile
        }
        requested++;
        if (gate.request(new CheckRequest(attemptId, a.bank(), a.createdAt(), false), now) instanceof Deferred d) {
            long retry = d.notBefore();
            scheduler.at(retry, () -> fire(attemptId, retry));
        }
    }
}
