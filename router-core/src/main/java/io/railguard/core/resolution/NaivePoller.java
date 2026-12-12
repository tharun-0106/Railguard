package io.railguard.core.resolution;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.status.StatusCheckGate.CheckRequest;
import io.railguard.core.time.Scheduler;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Reference resolver that ignores NPCI limits (DESIGN §8.1): checks every indeterminate attempt every
 * {@code intervalMillis} from its response until it resolves. It still goes through the
 * {@link StatusCheckGate}, which must be in {@link StatusCheckGate.Mode#BYPASS} so every check is sent
 * and every would-be violation counted. It is reported, never deployed: its runs break R4 and R5 by design.
 */
public final class NaivePoller implements PendingResolver {

    public static final String NAME = "naive";

    private final StatusCheckGate gate;
    private final Scheduler scheduler;
    private final long intervalMillis;
    // Unresolved attempts by id. Lookup only, never iterated.
    private final Map<Long, PendingAttempt> open = new HashMap<>();

    public NaivePoller(StatusCheckGate gate, Scheduler scheduler, long intervalMillis) {
        this.gate = Objects.requireNonNull(gate, "gate");
        if (gate.mode() != StatusCheckGate.Mode.BYPASS) {
            throw new IllegalArgumentException("the naive poller bypasses limits; give it a BYPASS gate");
        }
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        if (intervalMillis <= 0) {
            throw new IllegalArgumentException("intervalMillis must be positive: " + intervalMillis);
        }
        this.intervalMillis = intervalMillis;
    }

    /** Every 10 s. */
    public static NaivePoller everyTenSeconds(StatusCheckGate gate, Scheduler scheduler) {
        return new NaivePoller(gate, scheduler, 10_000);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void onIndeterminate(PendingAttempt attempt, long nowMillis) {
        open.put(attempt.attemptId(), attempt);
        long next = nowMillis + intervalMillis;
        scheduler.at(next, () -> poll(attempt.attemptId(), next));
    }

    @Override
    public void onResolved(long attemptId, Outcome outcome, long nowMillis) {
        if (open.remove(attemptId) != null) {
            gate.forget(attemptId);
        }
    }

    private void poll(long attemptId, long now) {
        PendingAttempt a = open.get(attemptId);
        if (a == null) {
            return;
        }
        gate.request(new CheckRequest(attemptId, a.bank(), a.createdAt(), false), now);
        long next = now + intervalMillis;
        scheduler.at(next, () -> poll(attemptId, next));
    }
}
