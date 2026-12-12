package io.railguard.core.status;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.status.StatusCheckGate.Bank;
import io.railguard.core.status.StatusCheckGate.CheckRequest;
import io.railguard.core.status.StatusCheckGate.Deferred;
import io.railguard.core.status.StatusCheckGate.Mode;
import io.railguard.core.status.StatusCheckGate.Result;
import io.railguard.core.status.StatusCheckGate.Rule;
import io.railguard.core.status.StatusCheckGate.Sent;
import io.railguard.core.status.StatusCheckLimits.BankBudget;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;

/**
 * Every NPCI rule and the token bucket, checked against random request sequences. The checks the
 * gate sends are verified against independent statements of each rule (not the gate's own
 * bookkeeping). Sequences are built from a jqwik-chosen seed, so failures shrink and replay.
 */
class StatusCheckGatePropertyTest {

    static final StatusCheckLimits LIMITS = StatusCheckGateTest.LIMITS;
    static final PeakHours PEAK_HOURS = StatusCheckGateTest.PEAK_HOURS;
    /** Small budgets so every rule binds: 2 tokens/s burst 4 peak 1; 0.5 tokens/s burst 1 peak 1; 10/s burst 20 peak 5. */
    static final List<Bank> BANKS = List.of(new Bank("small", 4), new Bank("tiny", 1), new Bank("mid", 20));
    static final long[] STARTS = {
        StatusCheckGateTest.OFF_PEAK,
        StatusCheckGateTest.PEAK,
        StatusCheckGateTest.DAY + 10 * 3_600_000L - 120_000, // crosses into peak hours
        StatusCheckGateTest.DAY + 13 * 3_600_000L - 120_000, // crosses out of peak hours
    };

    record Request(long time, long attempt, int bank, long created, boolean customer) {
        CheckRequest toCheck() {
            return new CheckRequest(attempt, BANKS.get(bank).id(), created, customer);
        }
    }

    record SentCheck(long time, long attempt, int bank, long created, boolean customer) {}

    /** Requests in time order: a few attempts per bank, asked about at random, often too early or too often. */
    static List<Request> requests(long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        long start = STARTS[rng.nextInt(STARTS.length)];
        int attempts = 1 + rng.nextInt(25);
        long[] created = new long[attempts + 1];
        int[] bank = new int[attempts + 1];
        for (int a = 1; a <= attempts; a++) {
            created[a] = start + rng.nextLong(600_000);
            bank[a] = rng.nextInt(BANKS.size());
        }
        int n = 1 + rng.nextInt(200);
        List<Request> out = new ArrayList<>(n);
        long t = start;
        for (int i = 0; i < n; i++) {
            // mostly bursts in the same millisecond or second, sometimes long gaps
            t += switch (rng.nextInt(5)) {
                case 0 -> 0;
                case 1 -> rng.nextLong(1_000);
                case 2 -> rng.nextLong(30_000);
                case 3 -> rng.nextLong(600_000);
                default -> rng.nextLong(3_000_000);
            };
            int a = 1 + rng.nextInt(attempts);
            out.add(new Request(Math.max(t, created[a]), a, bank[a], created[a], rng.nextInt(5) == 0));
        }
        out.sort((x, y) -> Long.compare(x.time(), y.time())); // stable
        return out;
    }

    /** Runs the requests through an enforcing gate; returns the checks that reached the client. */
    static List<SentCheck> runEnforcing(List<Request> requests, List<Deferred> deferrals) {
        List<SentCheck> sent = new ArrayList<>();
        Request[] current = new Request[1];
        StatusCheckGate gate = new StatusCheckGate(LIMITS, BANKS, PEAK_HOURS, (id, customer) -> {
            Request r = current[0];
            sent.add(new SentCheck(r.time(), id, r.bank(), r.created(), customer));
        }, Mode.ENFORCE);
        for (Request r : requests) {
            current[0] = r;
            int before = sent.size();
            Result result = gate.request(r.toCheck(), r.time());
            if (result instanceof Deferred d) {
                assertThat(sent).as("a deferred request is never sent").hasSize(before);
                assertThat(d.notBefore()).as("deferral points to the future").isGreaterThan(r.time());
                assertThat(d.rules()).isNotEmpty();
                deferrals.add(d);
            } else {
                assertThat(sent).as("a sent request reaches the client exactly once").hasSize(before + 1);
            }
        }
        for (Rule rule : Rule.values()) {
            assertThat(gate.wouldBreak(rule)).isZero();
        }
        return sent;
    }

    /** The generator has teeth: across a few hundred sequences, every rule defers something and checks get sent. */
    @org.junit.jupiter.api.Test
    void generatedSequencesExerciseEveryRule() {
        List<Deferred> deferrals = new ArrayList<>();
        long sent = 0;
        for (long seed = 0; seed < 300; seed++) {
            sent += runEnforcing(requests(seed), deferrals).size();
        }
        for (Rule rule : Rule.values()) {
            assertThat(deferrals.stream().filter(d -> d.rules().contains(rule)).count()).as(rule.name()).isPositive();
        }
        assertThat(sent).isPositive();
    }

    @Property(tries = 10_000)
    void noCheckBeforeTheMinimumDelay(@ForAll long seed) {
        for (SentCheck c : runEnforcing(requests(seed), new ArrayList<>())) {
            assertThat(c.time() - c.created()).isGreaterThanOrEqualTo(LIMITS.minDelayMs());
        }
    }

    @Property(tries = 10_000)
    void atMostThreeChecksPerAttemptInAnyTwoHourWindow(@ForAll long seed) {
        List<SentCheck> sent = runEnforcing(requests(seed), new ArrayList<>());
        for (SentCheck c : sent) {
            long inWindow = sent.stream()
                    .filter(o -> o.attempt() == c.attempt() && o.time() <= c.time()
                            && o.time() > c.time() - LIMITS.windowMs())
                    .count();
            assertThat(inWindow).isLessThanOrEqualTo(LIMITS.maxChecksPerAttempt());
        }
    }

    @Property(tries = 10_000)
    void peakHourCapOnNonCustomerChecksPerBankSecond(@ForAll long seed) {
        Map<String, Integer> perBankSecond = new HashMap<>();
        for (SentCheck c : runEnforcing(requests(seed), new ArrayList<>())) {
            if (!c.customer() && PEAK_HOURS.isPeak(c.time())) {
                int count = perBankSecond.merge(c.bank() + "@" + Math.floorDiv(c.time(), 1000L), 1, Integer::sum);
                int cap = LIMITS.budgetFor(BANKS.get(c.bank()).capacityPerSecond()).peakNonCustomerPerSecond();
                assertThat(count).isLessThanOrEqualTo(cap);
            }
        }
    }

    /** Token bucket, stated independently: in any interval [t1, t2], checks to a bank ≤ burst + rate · (t2 − t1). */
    @Property(tries = 10_000)
    void tokenBucketBoundsChecksInEveryInterval(@ForAll long seed) {
        List<SentCheck> sent = runEnforcing(requests(seed), new ArrayList<>());
        for (int b = 0; b < BANKS.size(); b++) {
            int bank = b;
            BankBudget budget = LIMITS.budgetFor(BANKS.get(b).capacityPerSecond());
            long[] times = sent.stream().filter(c -> c.bank() == bank).mapToLong(SentCheck::time).toArray();
            for (int i = 0; i < times.length; i++) {
                for (int j = i; j < times.length; j++) {
                    long checks = j - i + 1;
                    long allowance = budget.capacityMicros() + budget.refillPerMs() * (times[j] - times[i]);
                    assertThat(checks * BankBudget.MICROS_PER_TOKEN).isLessThanOrEqualTo(allowance);
                }
            }
        }
    }

    /** A deferred request asked again at its notBefore, with no traffic in between, is sent. */
    @Property(tries = 10_000)
    void retryAtNotBeforeIsSentWhenNothingElseIntervenes(@ForAll long seed) {
        StatusCheckGate gate = new StatusCheckGate(LIMITS, BANKS, PEAK_HOURS, (id, customer) -> {}, Mode.ENFORCE);
        long now = Long.MIN_VALUE;
        for (Request r : requests(seed)) {
            now = Math.max(now, r.time());
            Result result = gate.request(r.toCheck(), now);
            if (result instanceof Deferred d) {
                now = d.notBefore();
                assertThat(gate.request(r.toCheck(), now)).as("retry at %d after %s", now, d).isInstanceOf(Sent.class);
            }
        }
    }

    /** Bypass mode sends every request and counts, per rule, exactly the checks an independent recount finds. */
    @Property(tries = 10_000)
    void bypassCountsMatchAnIndependentRecount(@ForAll long seed) {
        List<Request> requests = requests(seed);
        int[] calls = new int[1];
        StatusCheckGate gate = new StatusCheckGate(LIMITS, BANKS, PEAK_HOURS, (id, c) -> calls[0]++, Mode.BYPASS);
        for (Request r : requests) {
            assertThat(gate.request(r.toCheck(), r.time())).isInstanceOf(Sent.class);
        }
        assertThat(calls[0]).isEqualTo(requests.size());

        long early = 0;
        long overCap = 0;
        long overPeak = 0;
        long noToken = 0;
        Map<String, Integer> perBankSecond = new HashMap<>();
        long[] tokens = new long[BANKS.size()];
        long[] last = new long[BANKS.size()];
        boolean[] started = new boolean[BANKS.size()];
        for (int i = 0; i < requests.size(); i++) {
            Request r = requests.get(i);
            if (r.time() - r.created() < LIMITS.minDelayMs()) {
                early++;
            }
            long inWindow = 0;
            for (int j = 0; j <= i; j++) {
                Request o = requests.get(j);
                if (o.attempt() == r.attempt() && o.time() > r.time() - LIMITS.windowMs()) {
                    inWindow++;
                }
            }
            if (inWindow > LIMITS.maxChecksPerAttempt()) {
                overCap++;
            }
            BankBudget budget = LIMITS.budgetFor(BANKS.get(r.bank()).capacityPerSecond());
            if (!r.customer() && PEAK_HOURS.isPeak(r.time())) {
                int count = perBankSecond.merge(r.bank() + "@" + Math.floorDiv(r.time(), 1000L), 1, Integer::sum);
                if (count > budget.peakNonCustomerPerSecond()) {
                    overPeak++;
                }
            }
            int b = r.bank();
            tokens[b] = started[b]
                    ? Math.min(budget.capacityMicros(), tokens[b] + budget.refillPerMs() * (r.time() - last[b]))
                    : budget.capacityMicros();
            started[b] = true;
            last[b] = r.time();
            if (tokens[b] >= BankBudget.MICROS_PER_TOKEN) {
                tokens[b] -= BankBudget.MICROS_PER_TOKEN;
            } else {
                noToken++;
            }
        }
        assertThat(gate.wouldBreak(Rule.MIN_DELAY)).isEqualTo(early);
        assertThat(gate.wouldBreak(Rule.PER_ATTEMPT_CAP)).isEqualTo(overCap);
        assertThat(gate.wouldBreak(Rule.PEAK_CAP)).isEqualTo(overPeak);
        assertThat(gate.wouldBreak(Rule.TOKEN_BUCKET)).isEqualTo(noToken);
        assertThat(gate.sent()).isEqualTo(requests.size());
    }

    /**
     * Preview is the request's answer without its effects: before each request, preview gives the
     * same answer (deferral time and rules included), changes no state (a second preview agrees),
     * sends nothing and counts nothing.
     */
    @Property(tries = 10_000)
    void previewAnswersLikeRequestAndChangesNothing(@ForAll long seed) {
        int[] calls = new int[1];
        StatusCheckGate gate = new StatusCheckGate(LIMITS, BANKS, PEAK_HOURS, (id, customer) -> calls[0]++,
                Mode.ENFORCE);
        for (Request r : requests(seed)) {
            long deferredBefore = 0;
            for (Rule rule : Rule.values()) {
                deferredBefore += gate.deferred(rule);
            }
            int callsBefore = calls[0];
            long sentBefore = gate.sent();
            int inWindowBefore = gate.checksInWindow(r.attempt(), r.time());
            Result preview = gate.preview(r.toCheck(), r.time());
            assertThat(gate.preview(r.toCheck(), r.time())).isEqualTo(preview);
            long deferredAfter = 0;
            for (Rule rule : Rule.values()) {
                deferredAfter += gate.deferred(rule);
            }
            assertThat(deferredAfter).isEqualTo(deferredBefore);
            assertThat(calls[0]).isEqualTo(callsBefore);
            assertThat(gate.sent()).isEqualTo(sentBefore);
            assertThat(gate.checksInWindow(r.attempt(), r.time())).isEqualTo(inWindowBefore);

            Result result = gate.request(r.toCheck(), r.time());
            assertThat(result).isEqualTo(preview);
            assertThat(gate.checksInWindow(r.attempt(), r.time()))
                    .isEqualTo(inWindowBefore + (result instanceof Sent ? 1 : 0));
        }
    }
}
