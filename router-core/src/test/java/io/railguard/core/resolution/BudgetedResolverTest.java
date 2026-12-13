package io.railguard.core.resolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import io.railguard.core.resolution.ResolversTest.FakeScheduler;
import io.railguard.core.status.PeakHours;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.status.StatusCheckGate.Bank;
import io.railguard.core.status.StatusCheckGate.Mode;
import io.railguard.core.status.StatusCheckGate.Rule;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.ToDoubleFunction;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

class BudgetedResolverTest {

    static final long T0 = ResolversTest.T0;
    static final long ONE = BudgetedResolver.MICROS_PER_CHECK;

    record Check(long time, long attempt) {}

    /** Scores by a function of the attempt; records what it is told. */
    static final class StubAllocator implements CheckAllocator {
        final ToDoubleFunction<PendingAttempt> score;
        final List<Long> opened = new ArrayList<>();
        final List<Long> resolved = new ArrayList<>();
        final List<CheckCandidate> scored = new ArrayList<>();

        StubAllocator(ToDoubleFunction<PendingAttempt> score) {
            this.score = score;
        }

        @Override
        public String name() {
            return "stub";
        }

        @Override
        public void opened(PendingAttempt attempt, long nowMillis) {
            opened.add(attempt.attemptId());
        }

        @Override
        public void resolved(long attemptId, Outcome outcome, long nowMillis) {
            resolved.add(attemptId);
        }

        @Override
        public void score(List<CheckCandidate> candidates, long nowMillis, double[] scores) {
            scored.addAll(candidates);
            for (int i = 0; i < candidates.size(); i++) {
                scores[i] = score.applyAsDouble(candidates.get(i).attempt());
            }
        }
    }

    FakeScheduler scheduler = new FakeScheduler();
    final List<Check> checks = new ArrayList<>();

    StatusCheckGate gate(int... capacities) {
        List<Bank> banks = new ArrayList<>();
        for (int b = 0; b < capacities.length; b++) {
            banks.add(new Bank("bank-" + b, capacities[b]));
        }
        return new StatusCheckGate(ResolversTest.LIMITS, banks, PeakHours.none(),
                (id, customer) -> checks.add(new Check(scheduler.now, id)), Mode.ENFORCE);
    }

    static PendingAttempt pending(long id, int bank, long created) {
        return new PendingAttempt(id, id, "psp-a", "bank-" + bank, PaymentMethod.UPI_COLLECT, Kind.PENDING, created,
                created + 1_000);
    }

    BudgetedResolver resolver(StatusCheckGate gate, CheckAllocator allocator, long microsPerIntent) {
        return new BudgetedResolver(gate, scheduler, allocator, microsPerIntent, BudgetedResolver.DEFAULT_TICK_MILLIS);
    }

    @Test
    void neverSpendsMoreThanTheCreditEarned() {
        StatusCheckGate gate = gate(100);
        BudgetedResolver r = resolver(gate, new StubAllocator(a -> 0), ONE / 4);
        for (long id = 1; id <= 20; id++) {
            r.onIndeterminate(pending(id, 0, T0), T0 + 1_000);
        }
        for (int i = 0; i < 10; i++) {
            r.onRouted(T0);
        }
        scheduler.runUntil(T0 + 3_600_000);
        assertThat(r.accruedMicros()).isEqualTo(10 * ONE / 4);
        assertThat(checks).hasSize(2);
        assertThat(r.spent()).isEqualTo(2);
    }

    @Test
    void unspentCreditCarriesOverUntilSomethingIsEligible() {
        BudgetedResolver r = resolver(gate(100), new StubAllocator(a -> 0), ONE);
        for (int i = 0; i < 5; i++) {
            r.onRouted(T0);
        }
        r.onIndeterminate(pending(1, 0, T0), T0 + 1_000);
        r.onIndeterminate(pending(2, 0, T0), T0 + 1_000);
        scheduler.runUntil(T0 + 89_000);
        assertThat(checks).isEmpty(); // nothing allowed before 90 s
        scheduler.runUntil(T0 + 90_000);
        // both checked at the first tick they are allowed (one check per attempt per tick)
        assertThat(checks).containsExactly(new Check(T0 + 90_000, 1), new Check(T0 + 90_000, 2));
        scheduler.runUntil(T0 + 3_600_000);
        assertThat(r.spent()).isEqualTo(5);
        assertThat(checks.stream().filter(c -> c.attempt() == 1).count()).isLessThanOrEqualTo(3);
    }

    @Test
    void highestScoreFirstThenLowestAttemptId() {
        Map<Long, Double> score = Map.of(1L, 0.1, 2L, 0.9, 3L, 0.5, 4L, 0.9);
        BudgetedResolver r = resolver(gate(100), new StubAllocator(a -> score.get(a.attemptId())), ONE);
        for (long id = 1; id <= 4; id++) {
            r.onIndeterminate(pending(id, 0, T0), T0 + 1_000);
        }
        for (int i = 0; i < 3; i++) {
            r.onRouted(T0);
        }
        scheduler.runUntil(T0 + 90_000);
        assertThat(checks).extracting(Check::attempt).containsExactly(2L, 4L, 3L);
    }

    @Test
    void aFullBankIsClosedForTheTickAndOtherBanksStillGetChecks() {
        StatusCheckGate gate = gate(1, 100); // bank-0: 0.5 checks/s, burst 1
        BudgetedResolver r = resolver(gate, new StubAllocator(a -> a.bank().equals("bank-0") ? 1 : 0), ONE);
        for (long id = 1; id <= 6; id++) {
            r.onIndeterminate(pending(id, id <= 3 ? 0 : 1, T0), T0 + 1_000);
        }
        for (int i = 0; i < 6; i++) {
            r.onRouted(T0);
        }
        scheduler.runUntil(T0 + 90_000);
        // one token on bank-0, then bank-1 takes the rest of the tick's credit
        assertThat(checks).extracting(Check::attempt).containsExactly(1L, 4L, 5L, 6L);
        for (long id : new long[] {1, 4, 5, 6}) {
            r.onResolved(id, Outcome.SUCCESS, T0 + 90_000);
        }
        scheduler.runUntil(T0 + 100_000);
        // bank-0 refills one token per 2 s; attempt 2 (same score as 3, lower id) gets both
        assertThat(checks).extracting(Check::attempt).containsExactly(1L, 4L, 5L, 6L, 2L, 2L);
        assertThat(checks.get(5).time() - checks.get(4).time()).isEqualTo(2_000);
        for (Rule rule : Rule.values()) {
            assertThat(gate.deferred(rule)).isZero();
        }
    }

    @Test
    void resolvedAttemptsAreNeverCheckedAndTheAllocatorHearsEverything() {
        StubAllocator allocator = new StubAllocator(a -> 0);
        BudgetedResolver r = resolver(gate(100), allocator, ONE);
        r.onIndeterminate(pending(1, 0, T0), T0 + 1_000);
        r.onIndeterminate(pending(2, 0, T0), T0 + 1_000);
        r.onResolved(1, Outcome.SUCCESS, T0 + 30_000);
        for (int i = 0; i < 10; i++) {
            r.onRouted(T0 + 30_000);
        }
        scheduler.runUntil(T0 + 7_200_000);
        assertThat(checks).extracting(Check::attempt).containsOnly(2L);
        assertThat(allocator.opened).containsExactly(1L, 2L);
        assertThat(allocator.resolved).containsExactly(1L);
        assertThat(r.openCount()).isEqualTo(1);
    }

    @Test
    void withEnoughSupplyItSpendsTheWholeBudget() {
        BudgetedResolver r = resolver(gate(100), new StubAllocator(a -> 0), BudgetedResolver.microCreditsPerIntent(50, 200));
        for (long id = 1; id <= 100; id++) {
            r.onIndeterminate(pending(id, 0, T0), T0 + 1_000);
        }
        for (int i = 0; i < 200; i++) {
            r.onRouted(T0 + 2_000);
        }
        scheduler.runUntil(T0 + 3_600_000);
        assertThat(r.spent()).isEqualTo(50);
    }

    @Test
    void stopsTickingWhenNothingIsOpen() {
        BudgetedResolver r = resolver(gate(100), new StubAllocator(a -> 0), 0);
        r.onIndeterminate(pending(1, 0, T0), T0 + 1_000);
        r.onResolved(1, Outcome.SUCCESS, T0 + 1_500);
        scheduler.runUntil(T0 + 10_000);
        assertThat(scheduler.queue).isEmpty();
    }

    @Test
    void needsAnEnforcingGateAndRoundsCreditDown() {
        StatusCheckGate bypass = new StatusCheckGate(ResolversTest.LIMITS, List.of(new Bank("bank-0", 10)),
                PeakHours.none(), (id, c) -> {}, Mode.BYPASS);
        assertThatThrownBy(() -> resolver(bypass, new StubAllocator(a -> 0), 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(BudgetedResolver.microCreditsPerIntent(1, 3)).isEqualTo(333_333);
        assertThat(BudgetedResolver.microCreditsPerIntent(14_000, 200_000)).isEqualTo(70_000);
    }

    /**
     * Random interleavings of routed intents, pending attempts on three banks and resolutions: the
     * resolver never spends more than its whole credits, checks only open attempts at least 90 s old,
     * at most 3 per attempt in 2 h, and never makes the gate defer.
     */
    @Property(tries = 300)
    void spendsWithinCreditAndOnlyOnOpenEligibleAttempts(@ForAll long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        scheduler = new FakeScheduler(); // jqwik reuses the instance across tries
        checks.clear();
        StatusCheckGate gate = gate(1, 4, 40);
        long perIntent = rng.nextLong(ONE / 2);
        BudgetedResolver r = resolver(gate, new StubAllocator(a -> (a.attemptId() * 7919) % 13), perIntent);
        Map<Long, PendingAttempt> created = new HashMap<>();
        Set<Long> openNow = new HashSet<>();
        Map<Long, Long> resolvedAt = new HashMap<>();
        long t = T0;
        long routed = 0;
        long nextId = 1;
        int sentSoFar = 0;
        for (int step = 0; step < 400; step++) {
            t += rng.nextLong(20_000);
            scheduler.runUntil(t);
            // every check since the last step was of an attempt open at the time
            for (int i = sentSoFar; i < checks.size(); i++) {
                Check c = checks.get(i);
                PendingAttempt a = created.get(c.attempt());
                assertThat(a).isNotNull();
                assertThat(c.time()).isGreaterThanOrEqualTo(a.createdAt() + 90_000);
                Long gone = resolvedAt.get(c.attempt());
                assertThat(gone == null || c.time() <= gone).isTrue();
            }
            sentSoFar = checks.size();
            switch (rng.nextInt(3)) {
                case 0 -> {
                    r.onRouted(t);
                    routed++;
                }
                case 1 -> {
                    PendingAttempt a = pending(nextId++, rng.nextInt(3), t);
                    created.put(a.attemptId(), a);
                    openNow.add(a.attemptId());
                    r.onIndeterminate(a, t);
                }
                default -> {
                    if (!openNow.isEmpty()) {
                        long id = openNow.stream().sorted().skip(rng.nextInt(openNow.size())).findFirst().orElseThrow();
                        openNow.remove(id);
                        resolvedAt.put(id, t);
                        r.onResolved(id, Outcome.SUCCESS, t);
                    }
                }
            }
            assertThat(r.spent()).isLessThanOrEqualTo(routed * perIntent / ONE);
        }
        scheduler.runUntil(t + 7_200_000);
        assertThat(r.spent()).isEqualTo(checks.size()).isLessThanOrEqualTo(routed * perIntent / ONE);
        Map<Long, List<Long>> perAttempt = new HashMap<>();
        for (Check c : checks) {
            perAttempt.computeIfAbsent(c.attempt(), k -> new ArrayList<>()).add(c.time());
        }
        for (List<Long> times : perAttempt.values()) {
            for (int i = 3; i < times.size(); i++) {
                assertThat(times.get(i) - times.get(i - 3)).isGreaterThanOrEqualTo(7_200_000); // half-open window, as the gate
            }
        }
        for (Rule rule : Rule.values()) {
            assertThat(gate.deferred(rule)).isZero();
        }
    }
    @Test
    void restoreResumesOpenAttemptsWithTheirHistoryAndCredit() {
        StatusCheckGate gate = gate(100);
        PendingAttempt checkedTwice = pending(1, 0, T0);
        PendingAttempt neverChecked = pending(2, 0, T0);
        // the gate already holds the check history (the live service replays it before restoring)
        scheduler.now = T0 + 90_000;
        gate.request(new StatusCheckGate.CheckRequest(1, "bank-0", T0, false), T0 + 90_000);
        scheduler.now = T0 + 600_000;
        gate.request(new StatusCheckGate.CheckRequest(1, "bank-0", T0, false), T0 + 600_000);
        checks.clear();
        StubAllocator allocator = new StubAllocator(a -> a.attemptId());
        BudgetedResolver r = resolver(gate, allocator, 0);

        r.restore(List.of(new BudgetedResolver.Restored(checkedTwice, 2, T0 + 600_000),
                new BudgetedResolver.Restored(neverChecked, 0, CheckCandidate.NEVER)), 2 * ONE, T0 + 700_500);

        assertThat(r.openCount()).isEqualTo(2);
        assertThat(r.creditMicros()).isEqualTo(2 * ONE);
        assertThat(allocator.opened).as("the caller replays openings itself").isEmpty();
        scheduler.runUntil(T0 + 701_000);
        assertThat(checks).containsExactly(new Check(T0 + 701_000, 2), new Check(T0 + 701_000, 1));
        assertThat(allocator.scored).anySatisfy(c -> {
            assertThat(c.attempt().attemptId()).isEqualTo(1);
            assertThat(c.checksSent()).isEqualTo(2);
            assertThat(c.lastCheckAt()).isEqualTo(T0 + 600_000);
            assertThat(c.checksLeft()).isEqualTo(1);
        });
        assertThat(r.creditMicros()).isZero();
        r.onResolved(1, Outcome.SUCCESS, T0 + 702_000);
        assertThat(allocator.resolved).containsExactly(1L);
    }

    @Test
    void restoreNeedsAFreshResolver() {
        BudgetedResolver r = resolver(gate(100), new StubAllocator(a -> 0), ONE);
        r.onIndeterminate(pending(1, 0, T0), T0 + 1_000);
        assertThatThrownBy(() -> r.restore(List.of(), 0, T0 + 2_000)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new BudgetedResolver.Restored(pending(2, 0, T0), 1, CheckCandidate.NEVER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void restoreWithNothingOpenDoesNotTick() {
        BudgetedResolver r = resolver(gate(100), new StubAllocator(a -> 0), ONE);
        r.restore(List.of(), 3 * ONE, T0);
        assertThat(scheduler.queue).isEmpty();
        r.onIndeterminate(pending(1, 0, T0), T0 + 1_000);
        scheduler.runUntil(T0 + 90_000);
        assertThat(checks).containsExactly(new Check(T0 + 90_000, 1));
    }
}
