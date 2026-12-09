package io.railguard.sim.world;

import io.railguard.core.status.StatusCheckResult;
import io.railguard.core.time.Clock;
import io.railguard.sim.scenario.Scenario;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The banks' status API as seen through the PSPs. Returns an attempt's current true state.
 *
 * <p>Each bank absorbs {@code statusApiCapacityPerSecond} calls per second (fixed
 * one-second windows of simulated time). A call over capacity is refused ({@code Unavailable}) and
 * puts the bank into overload until {@code durationMs} after that call; while overloaded, new
 * attempts at the bank see higher technical-decline and timeout rates. Incidents may shrink a bank's
 * capacity for a while ({@code STATUS_API_CAPACITY_MULTIPLIER}; at least one call per second remains).
 * The router may reach it only through its {@code StatusCheckGate}.
 */
public final class StatusApi {

    private final Clock clock;
    private final IncidentSchedule incidents;
    private final int[] capacity;
    private final long overloadMillis;
    private final long[] windowSecond;
    private final int[] callsInWindow;
    private final long[] overloadedUntil;
    private final long[] calls;
    private final long[] refused;
    private final int[] peakPerSecond;
    // Lookup only, never iterated: iteration order cannot affect results.
    private final Map<Long, Attempt> inFlight = new HashMap<>();

    public StatusApi(List<Scenario.BankSpec> banks, Scenario.OverloadSpec overload, Clock clock) {
        this(banks, overload, IncidentSchedule.none(), clock);
    }

    public StatusApi(List<Scenario.BankSpec> banks, Scenario.OverloadSpec overload, IncidentSchedule incidents,
            Clock clock) {
        this.clock = clock;
        this.incidents = incidents;
        int n = banks.size();
        capacity = banks.stream().mapToInt(Scenario.BankSpec::statusApiCapacityPerSecond).toArray();
        overloadMillis = overload.durationMs();
        windowSecond = new long[n];
        Arrays.fill(windowSecond, Long.MIN_VALUE);
        callsInWindow = new int[n];
        overloadedUntil = new long[n];
        Arrays.fill(overloadedUntil, Long.MIN_VALUE);
        calls = new long[n];
        refused = new long[n];
        peakPerSecond = new int[n];
    }

    /** Makes an indeterminate attempt known to the status API (from its response onwards). */
    void register(Attempt attempt) {
        inFlight.put(attempt.id, attempt);
    }

    /**
     * The registered indeterminate attempt with this id.
     *
     * @throws IllegalArgumentException if there is none
     */
    Attempt attempt(long attemptId) {
        Attempt attempt = inFlight.get(attemptId);
        if (attempt == null) {
            throw new IllegalArgumentException("no indeterminate attempt with id " + attemptId);
        }
        return attempt;
    }

    /**
     * Checks one attempt.
     *
     * @throws IllegalArgumentException if the attempt is not an indeterminate attempt that has responded
     */
    public StatusCheckResult check(long attemptId) {
        Attempt attempt = inFlight.get(attemptId);
        if (attempt == null) {
            throw new IllegalArgumentException("no indeterminate attempt with id " + attemptId);
        }
        long now = clock.nowMillis();
        int b = attempt.bank;
        long second = Math.floorDiv(now, 1000L);
        if (second != windowSecond[b]) {
            windowSecond[b] = second;
            callsInWindow[b] = 0;
        }
        callsInWindow[b]++;
        calls[b]++;
        peakPerSecond[b] = Math.max(peakPerSecond[b], callsInWindow[b]);
        if (callsInWindow[b] > capacityNow(b, now)) {
            refused[b]++;
            overloadedUntil[b] = Math.max(overloadedUntil[b], now + overloadMillis);
            return StatusCheckResult.UNAVAILABLE;
        }
        if (now >= attempt.resolvedAt) {
            return new StatusCheckResult.Resolved(attempt.trueOutcome);
        }
        return StatusCheckResult.STILL_PENDING;
    }

    private int capacityNow(int bank, long now) {
        double m = incidents.statusCapacityMultiplier(bank, now);
        // The tolerance keeps e.g. 60 x 0.2 (= 11.999... after severity arithmetic) at 12.
        return m == 1 ? capacity[bank] : Math.max(1, (int) Math.floor(capacity[bank] * m + 1e-9));
    }

    /** Whether the bank is in an overload window now. */
    public boolean isOverloaded(int bank) {
        return clock.nowMillis() < overloadedUntil[bank];
    }

    /** Calls made to the bank's status API, including refused ones. */
    public long calls(int bank) {
        return calls[bank];
    }

    /** Calls refused for being over capacity. */
    public long refused(int bank) {
        return refused[bank];
    }

    /** Highest number of calls the bank received in one second. */
    public int peakCallsPerSecond(int bank) {
        return peakPerSecond[bank];
    }
}
