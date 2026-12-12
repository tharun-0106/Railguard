package io.railguard.core.status;

import io.railguard.core.status.StatusCheckLimits.BankBudget;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The only way to a status API (DESIGN §7, CLAUDE.md rule 4). The caller asks for a check; the gate
 * sends it through its {@link StatusApiClient} only if every rule allows it now, and otherwise
 * answers {@link Deferred} with the earliest time worth asking again. A deferred request is never
 * dropped silently: the caller gets the deferral and must ask again.
 *
 * <p>Rules, with the interpretation documented on {@link StatusCheckLimits}:
 * <ul>
 *   <li>{@link Rule#MIN_DELAY}: no check earlier than {@code minDelayMs} after the attempt was created;</li>
 *   <li>{@link Rule#PER_ATTEMPT_CAP}: at most {@code maxChecksPerAttempt} checks of one attempt in any
 *       sliding window of {@code windowMs}, customer-initiated checks included;</li>
 *   <li>{@link Rule#PEAK_CAP}: in peak hours, at most the bank's {@code peakNonCustomerPerSecond}
 *       non-customer checks per one-second window {@code floor(t / 1000)};</li>
 *   <li>{@link Rule#TOKEN_BUCKET}: every check takes one token from the bank's bucket, which starts
 *       full and refills continuously.</li>
 * </ul>
 *
 * <p>In {@link Mode#BYPASS} the gate sends every request and only counts the checks that would have
 * broken a rule. It exists for the naive-poller baseline, which is reported but never deployed.
 * Not thread-safe; time comes from the caller.
 */
public final class StatusCheckGate {

    /** Whether the gate enforces the rules or only counts would-be violations. */
    public enum Mode {
        ENFORCE,
        BYPASS
    }

    /** One status-check rule. */
    public enum Rule {
        MIN_DELAY,
        PER_ATTEMPT_CAP,
        PEAK_CAP,
        TOKEN_BUCKET
    }

    /**
     * A check the caller wants.
     *
     * @param attemptId         the indeterminate attempt to check
     * @param bank              its payer bank
     * @param attemptCreatedAt  when the attempt was created (sent to the PSP)
     * @param customerInitiated the user asked for the status
     */
    public record CheckRequest(long attemptId, String bank, long attemptCreatedAt, boolean customerInitiated) {
        public CheckRequest {
            Objects.requireNonNull(bank, "bank");
        }
    }

    /** The gate's answer. */
    public sealed interface Result {}

    /** The check was sent to the status API. */
    public record Sent() implements Result {}

    /**
     * The check was not sent. Ask again at {@code notBefore} or later; other traffic may still be in
     * the way then.
     *
     * @param notBefore earliest time at which every rule that refused it would allow it, absent other traffic
     * @param rules     the rules that refused it
     */
    public record Deferred(long notBefore, Set<Rule> rules) implements Result {
        public Deferred {
            rules = Set.copyOf(rules);
        }
    }

    /** A bank and its status-API capacity in calls per second. */
    public record Bank(String id, int capacityPerSecond) {
        public Bank {
            Objects.requireNonNull(id, "id");
        }
    }

    private static final Sent SENT = new Sent();

    private final StatusCheckLimits limits;
    private final PeakHours peakHours;
    private final StatusApiClient client;
    private final Mode mode;
    // Lookup only, never iterated.
    private final Map<String, Integer> bankIndex = new HashMap<>();
    private final BankBudget[] budgets;
    private final long[] tokens;
    private final long[] tokensAt;
    private final long[] peakSecond;
    private final int[] peakCount;
    // Sent check times per attempt, oldest first, pruned to the sliding window. Lookup only.
    private final Map<Long, long[]> checkTimes = new HashMap<>();

    private long sent;
    private final EnumMap<Rule, Long> deferred = new EnumMap<>(Rule.class);
    private final EnumMap<Rule, Long> wouldBreak = new EnumMap<>(Rule.class);

    public StatusCheckGate(StatusCheckLimits limits, List<Bank> banks, PeakHours peakHours, StatusApiClient client,
            Mode mode) {
        this.limits = Objects.requireNonNull(limits, "limits");
        this.peakHours = Objects.requireNonNull(peakHours, "peakHours");
        this.client = Objects.requireNonNull(client, "client");
        this.mode = Objects.requireNonNull(mode, "mode");
        int n = banks.size();
        budgets = new BankBudget[n];
        tokens = new long[n];
        tokensAt = new long[n];
        peakSecond = new long[n];
        peakCount = new int[n];
        for (int b = 0; b < n; b++) {
            Bank bank = banks.get(b);
            if (bankIndex.put(bank.id(), b) != null) {
                throw new IllegalArgumentException("bank listed twice: " + bank.id());
            }
            budgets[b] = limits.budgetFor(bank.capacityPerSecond());
            tokens[b] = budgets[b].capacityMicros();
            tokensAt[b] = Long.MIN_VALUE;
            peakSecond[b] = Long.MIN_VALUE;
        }
        for (Rule r : Rule.values()) {
            deferred.put(r, 0L);
            wouldBreak.put(r, 0L);
        }
    }

    public Mode mode() {
        return mode;
    }

    /**
     * Sends the check now if every rule allows it (or always, in {@link Mode#BYPASS}); otherwise
     * defers it.
     */
    public Result request(CheckRequest request, long now) {
        int b = bank(request);
        long[] times = pruned(request.attemptId(), now);
        long availableTokens = tokensAt(b, now);
        EnumSet<Rule> broken = EnumSet.noneOf(Rule.class);
        long notBefore = evaluate(request, now, b, times, availableTokens, broken);

        if (!broken.isEmpty() && mode == Mode.ENFORCE) {
            broken.forEach(r -> deferred.merge(r, 1L, Long::sum));
            return new Deferred(notBefore, broken);
        }
        broken.forEach(r -> wouldBreak.merge(r, 1L, Long::sum));

        // commit: record the check against every rule's state, then send
        long[] updated = Arrays.copyOf(times, times.length + 1);
        updated[times.length] = now;
        checkTimes.put(request.attemptId(), updated);
        boolean countsForPeak = !request.customerInitiated() && peakHours.isPeak(now);
        long second = Math.floorDiv(now, 1000L);
        if (countsForPeak) {
            if (second != peakSecond[b]) {
                peakSecond[b] = second;
                peakCount[b] = 0;
            }
            peakCount[b]++;
        }
        tokens[b] = availableTokens >= BankBudget.MICROS_PER_TOKEN
                ? availableTokens - BankBudget.MICROS_PER_TOKEN
                : availableTokens;
        tokensAt[b] = now;
        sent++;
        client.check(request.attemptId(), request.customerInitiated());
        return SENT;
    }

    /**
     * What {@link #request} would answer now, under the rules alone, without sending anything or
     * changing any state or counter: {@link Sent} if every rule allows the check, otherwise the
     * {@link Deferred} it would get. In {@link Mode#BYPASS} it still reports the rules a check would break.
     */
    public Result preview(CheckRequest request, long now) {
        int b = bank(request);
        EnumSet<Rule> broken = EnumSet.noneOf(Rule.class);
        long notBefore = evaluate(request, now, b, pruned(request.attemptId(), now), tokensAt(b, now), broken);
        return broken.isEmpty() ? SENT : new Deferred(notBefore, broken);
    }

    /** Checks of the attempt sent within the sliding window ending at {@code now}. */
    public int checksInWindow(long attemptId, long now) {
        return pruned(attemptId, now).length;
    }

    /** The per-attempt cap and window this gate enforces. */
    public StatusCheckLimits limits() {
        return limits;
    }

    private int bank(CheckRequest request) {
        Integer index = bankIndex.get(request.bank());
        if (index == null) {
            throw new IllegalArgumentException("unknown bank " + request.bank());
        }
        return index;
    }

    /** Adds every rule the check breaks now to {@code broken} and returns the earliest time worth asking again. */
    private long evaluate(CheckRequest request, long now, int b, long[] times, long availableTokens,
            EnumSet<Rule> broken) {
        long notBefore = now;

        long earliest = request.attemptCreatedAt() + limits.minDelayMs();
        if (now < earliest) {
            broken.add(Rule.MIN_DELAY);
            notBefore = Math.max(notBefore, earliest);
        }
        if (times.length >= limits.maxChecksPerAttempt()) {
            broken.add(Rule.PER_ATTEMPT_CAP);
            // the check that must leave the window for this one to fit
            long leaving = times[times.length - limits.maxChecksPerAttempt()];
            notBefore = Math.max(notBefore, leaving + limits.windowMs());
        }
        boolean countsForPeak = !request.customerInitiated() && peakHours.isPeak(now);
        long second = Math.floorDiv(now, 1000L);
        if (countsForPeak && second == peakSecond[b] && peakCount[b] >= budgets[b].peakNonCustomerPerSecond()) {
            broken.add(Rule.PEAK_CAP);
            notBefore = Math.max(notBefore, (second + 1) * 1000L);
        }
        if (availableTokens < BankBudget.MICROS_PER_TOKEN) {
            broken.add(Rule.TOKEN_BUCKET);
            long missing = BankBudget.MICROS_PER_TOKEN - availableTokens;
            long refill = budgets[b].refillPerMs();
            notBefore = Math.max(notBefore, now + (missing + refill - 1) / refill);
        }
        return notBefore;
    }

    /** Drops what the gate remembers about an attempt that is resolved and will not be checked again. */
    public void forget(long attemptId) {
        checkTimes.remove(attemptId);
    }

    /** Checks sent. */
    public long sent() {
        return sent;
    }

    /** Requests deferred because of {@code rule} (a request refused by two rules counts for both). */
    public long deferred(Rule rule) {
        return deferred.get(rule);
    }

    /** In {@link Mode#BYPASS}: checks sent that broke {@code rule}. Always 0 in {@link Mode#ENFORCE}. */
    public long wouldBreak(Rule rule) {
        return wouldBreak.get(rule);
    }

    /** Tokens in the bank's bucket at {@code now}, in micro-tokens, without changing the bucket. */
    private long tokensAt(int b, long now) {
        if (tokensAt[b] == Long.MIN_VALUE) {
            return tokens[b];
        }
        BankBudget budget = budgets[b];
        long elapsed = Math.max(0, now - tokensAt[b]);
        long refill = elapsed >= budget.capacityMicros() / budget.refillPerMs() + 1
                ? budget.capacityMicros()
                : elapsed * budget.refillPerMs();
        return Math.min(budget.capacityMicros(), tokens[b] + refill);
    }

    /** The attempt's sent check times still inside the sliding window ending at {@code now}. */
    private long[] pruned(long attemptId, long now) {
        long[] times = checkTimes.get(attemptId);
        if (times == null) {
            return new long[0];
        }
        int first = 0;
        while (first < times.length && times[first] <= now - limits.windowMs()) {
            first++;
        }
        return first == 0 ? times : Arrays.copyOfRange(times, first, times.length);
    }
}
