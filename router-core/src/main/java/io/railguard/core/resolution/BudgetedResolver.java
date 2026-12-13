package io.railguard.core.resolution;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.status.StatusCheckGate.CheckRequest;
import io.railguard.core.status.StatusCheckGate.Deferred;
import io.railguard.core.status.StatusCheckGate.Rule;
import io.railguard.core.time.Scheduler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Spends a status-check budget on the pending payments a {@link CheckAllocator} values most (DESIGN
 * §8.4, equal-budget protocol).
 *
 * <p><b>Budget.</b> Every routed intent earns {@code microCreditsPerIntent} micro-credits (one check =
 * 1,000,000); unspent credit carries over and a check needs a whole credit, so after N intents at most
 * ⌊N · microCreditsPerIntent / 10⁶⌋ checks have been sent.
 *
 * <p><b>Ticks.</b> Every {@code tickMillis} while any attempt is open (idle when credit &lt; 1): the
 * candidates are the open attempts the gate would let it check now, minimum delay and per-attempt cap
 * included; the allocator scores them; the highest scores are checked first (ties by attempt id) while
 * credit lasts. A bank whose token bucket or peak cap refuses a check is closed for the tick. Every
 * check is previewed before it is requested, so the gate never has to defer this resolver.
 * Not thread-safe; time comes from the caller.
 */
public final class BudgetedResolver implements PendingResolver {

    public static final long MICROS_PER_CHECK = 1_000_000L;
    /** Allocation tick: 1 s of simulated time. */
    public static final long DEFAULT_TICK_MILLIS = 1_000;

    private static final class Open {
        final PendingAttempt attempt;
        final CheckRequest request;
        int sent;
        long lastCheckAt = CheckCandidate.NEVER;

        Open(PendingAttempt attempt) {
            this.attempt = attempt;
            this.request = new CheckRequest(attempt.attemptId(), attempt.bank(), attempt.createdAt(), false);
        }
    }

    private final StatusCheckGate gate;
    private final Scheduler scheduler;
    private final CheckAllocator allocator;
    private final long microCreditsPerIntent;
    private final long tickMillis;
    // Insertion order: candidates are built in a deterministic order.
    private final LinkedHashMap<Long, Open> open = new LinkedHashMap<>();
    private long credit;
    private long accrued;
    private long spent;
    private boolean ticking;

    public BudgetedResolver(StatusCheckGate gate, Scheduler scheduler, CheckAllocator allocator,
            long microCreditsPerIntent, long tickMillis) {
        this.gate = Objects.requireNonNull(gate, "gate");
        if (gate.mode() != StatusCheckGate.Mode.ENFORCE) {
            throw new IllegalArgumentException("the budgeted resolver runs behind an enforcing gate");
        }
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.allocator = Objects.requireNonNull(allocator, "allocator");
        if (microCreditsPerIntent < 0 || tickMillis <= 0) {
            throw new IllegalArgumentException("microCreditsPerIntent must be >= 0 and tickMillis > 0");
        }
        this.microCreditsPerIntent = microCreditsPerIntent;
        this.tickMillis = tickMillis;
    }

    /** Micro-credits per intent for a budget of {@code checks} over {@code intents} intents, rounded down. */
    public static long microCreditsPerIntent(double checks, long intents) {
        if (!(checks >= 0) || intents <= 0) {
            throw new IllegalArgumentException("checks must be >= 0 and intents > 0");
        }
        return (long) Math.floor(checks * MICROS_PER_CHECK / intents);
    }

    @Override
    public String name() {
        return allocator.name();
    }

    public CheckAllocator allocator() {
        return allocator;
    }

    /** Checks sent. */
    public long spent() {
        return spent;
    }

    /** Micro-credits earned so far. */
    public long accruedMicros() {
        return accrued;
    }

    /** Attempts open now. */
    public int openCount() {
        return open.size();
    }

    @Override
    public void onRouted(long nowMillis) {
        credit += microCreditsPerIntent;
        accrued += microCreditsPerIntent;
    }

    @Override
    public void onIndeterminate(PendingAttempt attempt, long nowMillis) {
        if (open.putIfAbsent(attempt.attemptId(), new Open(attempt)) != null) {
            throw new IllegalStateException("attempt " + attempt.attemptId() + " is already open");
        }
        allocator.opened(attempt, nowMillis);
        startTicking(nowMillis);
    }

    private void startTicking(long nowMillis) {
        if (!ticking) {
            ticking = true;
            long next = Math.floorDiv(nowMillis, tickMillis) * tickMillis + tickMillis;
            scheduler.at(next, () -> tick(next));
        }
    }

    /**
     * An attempt that was open before a restart, with the checks sent for it so far.
     *
     * @param lastCheckAt when the last check was sent, or {@link CheckCandidate#NEVER} if none was
     */
    public record Restored(PendingAttempt attempt, int checksSent, long lastCheckAt) {
        public Restored {
            Objects.requireNonNull(attempt, "attempt");
            if (checksSent < 0 || (checksSent == 0) != (lastCheckAt == CheckCandidate.NEVER)) {
                throw new IllegalArgumentException("checksSent must be >= 0, and lastCheckAt NEVER exactly when 0");
            }
        }
    }

    /**
     * Rebuilds the resolver's state after a restart (live service): the attempts still open, with their
     * check history, and the unspent credit. The allocator is not told of the attempts again: the caller
     * has already replayed their openings, in time order, into it. The gate must already hold their
     * check times. Ticking starts at the next tick boundary after {@code nowMillis} if anything is open.
     *
     * @throws IllegalStateException if the resolver already has open attempts or credit
     */
    public void restore(List<Restored> attempts, long creditMicros, long nowMillis) {
        if (!open.isEmpty() || credit != 0 || ticking) {
            throw new IllegalStateException("restore needs a fresh resolver");
        }
        if (creditMicros < 0) {
            throw new IllegalArgumentException("creditMicros must be >= 0: " + creditMicros);
        }
        for (Restored r : attempts) {
            Open o = new Open(r.attempt());
            o.sent = r.checksSent();
            o.lastCheckAt = r.lastCheckAt();
            if (open.putIfAbsent(r.attempt().attemptId(), o) != null) {
                throw new IllegalArgumentException("attempt " + r.attempt().attemptId() + " restored twice");
            }
        }
        credit = creditMicros;
        if (!open.isEmpty()) {
            startTicking(nowMillis);
        }
    }

    /** Unspent micro-credits. */
    public long creditMicros() {
        return credit;
    }

    @Override
    public void onResolved(long attemptId, Outcome outcome, long nowMillis) {
        if (open.remove(attemptId) != null) {
            gate.forget(attemptId);
        }
        allocator.resolved(attemptId, outcome, nowMillis);
    }

    private void tick(long now) {
        if (open.isEmpty()) {
            ticking = false;
            return;
        }
        long next = now + tickMillis;
        scheduler.at(next, () -> tick(next));
        if (credit >= MICROS_PER_CHECK) {
            allocate(now);
        }
    }

    private void allocate(long now) {
        int cap = gate.limits().maxChecksPerAttempt();
        long minDelay = gate.limits().minDelayMs();
        Set<String> closed = new HashSet<>(); // lookup only
        List<Open> eligible = new ArrayList<>();
        List<CheckCandidate> candidates = new ArrayList<>();
        for (Open o : open.values()) {
            if (now < o.attempt.createdAt() + minDelay || closed.contains(o.attempt.bank())) {
                continue;
            }
            if (gate.preview(o.request, now) instanceof Deferred d) {
                if (d.rules().contains(Rule.TOKEN_BUCKET) || d.rules().contains(Rule.PEAK_CAP)) {
                    if (!d.rules().contains(Rule.MIN_DELAY) && !d.rules().contains(Rule.PER_ATTEMPT_CAP)) {
                        closed.add(o.attempt.bank()); // the bank is full now for every attempt
                    }
                }
                continue;
            }
            eligible.add(o);
            candidates.add(new CheckCandidate(o.attempt, o.sent, o.lastCheckAt,
                    cap - gate.checksInWindow(o.attempt.attemptId(), now)));
        }
        if (candidates.isEmpty()) {
            return;
        }
        double[] scores = new double[candidates.size()];
        allocator.score(candidates, now, scores);
        Integer[] order = new Integer[candidates.size()];
        Arrays.setAll(order, i -> i);
        Arrays.sort(order, Comparator.comparingDouble((Integer i) -> -scores[i])
                .thenComparingLong(i -> eligible.get(i).attempt.attemptId()));
        closed.clear();
        for (int i : order) {
            if (credit < MICROS_PER_CHECK) {
                return;
            }
            Open o = eligible.get(i);
            if (closed.contains(o.attempt.bank())) {
                continue;
            }
            if (gate.preview(o.request, now) instanceof Deferred) {
                closed.add(o.attempt.bank()); // only bank-wide rules can have changed since the candidates were built
                continue;
            }
            if (gate.request(o.request, now) instanceof Deferred d) {
                throw new IllegalStateException("gate deferred a previewed check: " + d);
            }
            credit -= MICROS_PER_CHECK;
            spent++;
            o.sent++;
            o.lastCheckAt = now;
        }
    }
}
