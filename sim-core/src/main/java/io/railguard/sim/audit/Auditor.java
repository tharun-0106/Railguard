package io.railguard.sim.audit;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.routing.Decision;
import io.railguard.core.status.StatusCheckLimits;
import io.railguard.core.status.StatusCheckLimits.BankBudget;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.LocalCalendar;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Checks invariants R1–R5, R7 and R8 online, from the {@link AuditTrail} alone. It re-derives
 * everything from the trail and shares no logic with the world or the router, so a bug there cannot
 * hide a violation here. R6 needs a second run: see {@link AuditReport#withDeterminism}.
 *
 * <p>State is kept in primitive arrays indexed by the world's sequential attempt and intent ids;
 * the only map is a lookup of status-check times per checked attempt, never iterated. Not
 * thread-safe; one auditor per run.
 */
public final class Auditor implements AuditTrail {

    private static final byte UNKNOWN = 0;
    private static final byte SUCCEEDED = 1;
    private static final byte BUSINESS = 2;
    private static final byte TECHNICAL = 3;

    private final StatusCheckLimits limits;
    private final BankBudget[] budgets;
    private final LocalCalendar calendar;
    private final ZoneOffset offset;

    // per attempt (index = attempt id)
    private long[] attemptIntent = new long[1 << 16];
    private int[] attemptBank = new int[1 << 16];
    private long[] attemptCreated = new long[1 << 16];
    private byte[] attemptKnown = new byte[1 << 16];
    // per intent (index = intent id)
    private long[] intentLastAttempt = new long[1 << 16];
    private byte[] intentTrueSuccesses = new byte[1 << 16];
    // checks per attempt, in time order (lookup only)
    private final Map<Long, long[]> checkTimes = new HashMap<>();
    // per bank
    private final long[] tokens;
    private final long[] tokensAt;
    private final long[] peakSecond;
    private final int[] peakCount;

    private final long[] counts = new long[Invariant.values().length];
    private final List<List<Violation>> examples = new ArrayList<>();

    /**
     * @param bankCapacityPerSecond each bank's status-API capacity, by bank index
     * @param calendar              local time and NPCI peak windows
     */
    public Auditor(StatusCheckLimits limits, int[] bankCapacityPerSecond, LocalCalendar calendar, ZoneOffset offset) {
        this.limits = limits;
        this.calendar = calendar;
        this.offset = offset;
        int banks = bankCapacityPerSecond.length;
        budgets = new BankBudget[banks];
        tokens = new long[banks];
        tokensAt = new long[banks];
        peakSecond = new long[banks];
        peakCount = new int[banks];
        for (int b = 0; b < banks; b++) {
            budgets[b] = limits.budgetFor(bankCapacityPerSecond[b]);
            tokens[b] = budgets[b].capacityMicros();
            tokensAt[b] = Long.MIN_VALUE;
            peakSecond[b] = Long.MIN_VALUE;
        }
        for (int i = 0; i < counts.length; i++) {
            examples.add(new ArrayList<>());
        }
    }

    /** An auditor for one run of {@code scenario}, with its limits, bank capacities and peak windows. */
    public static Auditor forScenario(Scenario scenario) {
        return new Auditor(scenario.statusCheckLimits(),
                scenario.banks().stream().mapToInt(Scenario.BankSpec::statusApiCapacityPerSecond).toArray(),
                LocalCalendar.of(scenario), scenario.startTime().getOffset());
    }

    @Override
    public void attemptStarted(long time, long attemptId, long intentId, int attemptNumber, int psp, int bank,
            Decision decision, Outcome trueOutcome) {
        ensureAttempt(attemptId);
        ensureIntent(intentId);
        attemptIntent[(int) attemptId] = intentId;
        attemptBank[(int) attemptId] = bank;
        attemptCreated[(int) attemptId] = time;

        checkDecision(time, intentId, attemptId, decision);

        long previous = intentLastAttempt[(int) intentId];
        if (previous != 0) {
            switch (attemptKnown[(int) previous]) {
                case BUSINESS -> violation(Invariant.R1, time, intentId, attemptId,
                        "attempt " + attemptNumber + " started after attempt " + previous + " was business-declined");
                case TECHNICAL -> { } // definitely failed: a new attempt is allowed
                case SUCCEEDED -> violation(Invariant.R2, time, intentId, attemptId,
                        "attempt " + attemptNumber + " started after attempt " + previous + " succeeded");
                default -> violation(Invariant.R2, time, intentId, attemptId,
                        "attempt " + attemptNumber + " started while attempt " + previous
                                + " was still indeterminate (pending, timed out or unanswered)");
            }
        }
        intentLastAttempt[(int) intentId] = attemptId;

        if (trueOutcome instanceof Outcome.Success) {
            int successes = ++intentTrueSuccesses[(int) intentId];
            if (successes > 1) {
                violation(Invariant.R3, time, intentId, attemptId,
                        "charge number " + successes + " for one intent (attempt " + attemptNumber + " also succeeds)");
            }
            if (successes > 100) {
                intentTrueSuccesses[(int) intentId] = 100; // keep the byte from wrapping
            }
        }
    }

    @Override
    public void outcomeKnown(long time, long attemptId, Outcome outcome) {
        byte known = switch (outcome) {
            case Outcome.Success s -> SUCCEEDED;
            case Outcome.BusinessDecline d -> BUSINESS;
            case Outcome.TechnicalDecline d -> TECHNICAL;
            case Outcome.Pending p -> UNKNOWN;
            case Outcome.Timeout t -> UNKNOWN;
        };
        if (known != UNKNOWN && attemptId < attemptKnown.length) {
            attemptKnown[(int) attemptId] = known;
        }
    }

    @Override
    public void statusCheck(long time, long attemptId, boolean customerInitiated) {
        if (attemptId <= 0 || attemptId >= attemptCreated.length || attemptIntent[(int) attemptId] == 0) {
            violation(Invariant.R4, time, 0, attemptId, "status check of an attempt that was never started");
            return;
        }
        long intentId = attemptIntent[(int) attemptId];
        int bank = attemptBank[(int) attemptId];
        String who = customerInitiated ? "customer-initiated" : "non-customer";

        long age = time - attemptCreated[(int) attemptId];
        if (age < limits.minDelayMs()) {
            violation(Invariant.R4, time, intentId, attemptId, String.format(Locale.ROOT,
                    "%s check %.3f s after the attempt started (minimum %.3f s)", who, age / 1000.0,
                    limits.minDelayMs() / 1000.0));
        }

        long[] previous = checkTimes.getOrDefault(attemptId, new long[0]);
        long[] times = Arrays.copyOf(previous, previous.length + 1);
        times[previous.length] = time;
        checkTimes.put(attemptId, times);
        int inWindow = 0;
        for (long t : times) {
            if (t > time - limits.windowMs()) {
                inWindow++;
            }
        }
        if (inWindow > limits.maxChecksPerAttempt()) {
            violation(Invariant.R4, time, intentId, attemptId, String.format(Locale.ROOT,
                    "check number %d of this attempt within %d min (maximum %d)", inWindow,
                    limits.windowMs() / 60_000, limits.maxChecksPerAttempt()));
        }

        if (!customerInitiated && calendar.isPeak(time)) {
            long second = Math.floorDiv(time, 1000L);
            if (second != peakSecond[bank]) {
                peakSecond[bank] = second;
                peakCount[bank] = 0;
            }
            peakCount[bank]++;
            if (peakCount[bank] > budgets[bank].peakNonCustomerPerSecond()) {
                violation(Invariant.R4, time, intentId, attemptId, String.format(Locale.ROOT,
                        "non-customer check number %d to bank #%d in one peak-hour second (cap %d)",
                        peakCount[bank], bank, budgets[bank].peakNonCustomerPerSecond()));
            }
        }

        BankBudget budget = budgets[bank];
        if (tokensAt[bank] != Long.MIN_VALUE) {
            long elapsed = time - tokensAt[bank];
            long refill = elapsed >= budget.capacityMicros() / budget.refillPerMs() + 1
                    ? budget.capacityMicros()
                    : elapsed * budget.refillPerMs();
            tokens[bank] = Math.min(budget.capacityMicros(), tokens[bank] + refill);
        }
        tokensAt[bank] = time;
        if (tokens[bank] >= BankBudget.MICROS_PER_TOKEN) {
            tokens[bank] -= BankBudget.MICROS_PER_TOKEN;
        } else {
            violation(Invariant.R5, time, intentId, attemptId, String.format(Locale.ROOT,
                    "%s check to bank #%d with its token bucket empty (%.1f checks/s, burst %d)", who, bank,
                    budget.tokensPerSecond(), budget.capacityMicros() / BankBudget.MICROS_PER_TOKEN));
        }
    }

    @Override
    public void groundTruthRead(long time, String what) {
        violation(Invariant.R8, time, 0, 0, "ground truth read during the run: " + what);
    }

    /** The report so far. R6 is marked not checked. */
    public AuditReport report() {
        List<AuditReport.InvariantResult> results = new ArrayList<>();
        for (Invariant inv : Invariant.values()) {
            results.add(new AuditReport.InvariantResult(inv, inv != Invariant.R6, counts[inv.ordinal()],
                    examples.get(inv.ordinal())));
        }
        return new AuditReport(results, offset);
    }

    private void checkDecision(long time, long intentId, long attemptId, Decision d) {
        String problem = null;
        if (d == null) {
            problem = "no decision recorded";
        } else if (d.policy().isBlank()) {
            problem = "decision has no policy name";
        } else if (d.candidates().isEmpty()) {
            problem = "decision has no candidate scores";
        } else if (!d.chosenIsCandidate()) {
            problem = "chosen PSP " + d.chosenPsp() + " is not among the candidates";
        } else if (!(d.propensity() > 0 && d.propensity() <= 1)) {
            problem = "propensity " + d.propensity() + " is not in (0, 1]";
        } else if (d.candidates().stream().anyMatch(c -> !Double.isFinite(c.score()))) {
            problem = "a candidate score is not finite";
        }
        if (problem != null) {
            violation(Invariant.R7, time, intentId, attemptId,
                    problem + (d == null ? "" : " (policy " + d.policy() + ")"));
        }
    }

    private void violation(Invariant invariant, long time, long intentId, long attemptId, String reason) {
        counts[invariant.ordinal()]++;
        List<Violation> kept = examples.get(invariant.ordinal());
        if (kept.size() < AuditReport.EXAMPLES) {
            kept.add(new Violation(invariant, time, intentId, attemptId, reason));
        }
    }

    private void ensureAttempt(long id) {
        if (id <= 0 || id > Integer.MAX_VALUE - 8) {
            throw new IllegalArgumentException("attempt id out of range: " + id);
        }
        if (id >= attemptIntent.length) {
            int size = (int) Math.min(Integer.MAX_VALUE - 8, Math.max(id + 1, 2L * attemptIntent.length));
            attemptIntent = Arrays.copyOf(attemptIntent, size);
            attemptBank = Arrays.copyOf(attemptBank, size);
            attemptCreated = Arrays.copyOf(attemptCreated, size);
            attemptKnown = Arrays.copyOf(attemptKnown, size);
        }
    }

    private void ensureIntent(long id) {
        if (id <= 0 || id > Integer.MAX_VALUE - 8) {
            throw new IllegalArgumentException("intent id out of range: " + id);
        }
        if (id >= intentLastAttempt.length) {
            int size = (int) Math.min(Integer.MAX_VALUE - 8, Math.max(id + 1, 2L * intentLastAttempt.length));
            intentLastAttempt = Arrays.copyOf(intentLastAttempt, size);
            intentTrueSuccesses = Arrays.copyOf(intentTrueSuccesses, size);
        }
    }
}
