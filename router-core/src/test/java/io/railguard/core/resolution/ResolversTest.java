package io.railguard.core.resolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import io.railguard.core.status.PeakHours;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.status.StatusCheckGate.Bank;
import io.railguard.core.status.StatusCheckGate.Mode;
import io.railguard.core.status.StatusCheckGate.Rule;
import io.railguard.core.status.StatusCheckLimits;
import io.railguard.core.time.Scheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class ResolversTest {

    static final StatusCheckLimits LIMITS = new StatusCheckLimits(90_000, 3, 7_200_000, 0.5, 2, 0.25);
    static final long T0 = 1_756_684_800_000L + 8 * 3_600_000L; // 08:00 UTC, off-peak with no peak hours

    /** Runs tasks in time order, ties in scheduling order. */
    static final class FakeScheduler implements Scheduler {
        record Task(long time, long seq, Runnable run) {}

        final PriorityQueue<Task> queue = new PriorityQueue<>(
                (a, b) -> a.time() != b.time() ? Long.compare(a.time(), b.time()) : Long.compare(a.seq(), b.seq()));
        long now = T0;
        long seq;

        @Override
        public void at(long timeMillis, Runnable task) {
            assertThat(timeMillis).as("never schedules into the past").isGreaterThanOrEqualTo(now);
            queue.add(new Task(timeMillis, seq++, task));
        }

        void runUntil(long end) {
            while (!queue.isEmpty() && queue.peek().time() <= end) {
                Task t = queue.poll();
                now = t.time();
                t.run().run();
            }
            now = Math.max(now, end);
        }
    }

    record Check(long time, long attempt) {}

    final FakeScheduler scheduler = new FakeScheduler();
    final List<Check> checks = new ArrayList<>();

    StatusCheckGate gate(Mode mode, int capacity) {
        return new StatusCheckGate(LIMITS, List.of(new Bank("bank-a", capacity)), PeakHours.none(),
                (id, customer) -> checks.add(new Check(scheduler.now, id)), mode);
    }

    static PendingAttempt pending(long id, long created) {
        return new PendingAttempt(id, id, "psp-a", "bank-a", PaymentMethod.UPI_COLLECT, Kind.PENDING, created,
                created + 1_000);
    }

    @Test
    void scheduleChecksAt90sTenMinutesAndAnHourWithBoundedJitter() {
        for (long seed = 0; seed < 50; seed++) {
            checks.clear();
            ScheduleResolver resolver = new ScheduleResolver(gate(Mode.ENFORCE, 100), scheduler,
                    new SplittableRandom(seed), ScheduleResolver.Schedule.defaults());
            long created = scheduler.now;
            resolver.onIndeterminate(pending(1, created), created + 1_000);
            scheduler.runUntil(created + 3 * 3_600_000L);

            assertThat(checks).hasSize(3);
            assertThat(checks.get(0).time() - created).isEqualTo(90_000);
            assertThat(checks.get(1).time() - created).isBetween(540_000L, 660_000L);
            assertThat(checks.get(2).time() - created).isBetween(3_300_000L, 3_900_000L);
        }
    }

    @Test
    void scheduleStopsOnceResolved() {
        ScheduleResolver resolver = new ScheduleResolver(gate(Mode.ENFORCE, 100), scheduler, new SplittableRandom(1),
                ScheduleResolver.Schedule.defaults());
        resolver.onIndeterminate(pending(1, T0), T0 + 1_000);
        scheduler.runUntil(T0 + 100_000);
        resolver.onResolved(1, Outcome.SUCCESS, scheduler.now);
        scheduler.runUntil(T0 + 3 * 3_600_000L);

        assertThat(checks).hasSize(1);
    }

    @Test
    void timedOutAttemptsAreCheckedFromCreationNotResponse() {
        ScheduleResolver resolver = new ScheduleResolver(gate(Mode.ENFORCE, 100), scheduler, new SplittableRandom(1),
                ScheduleResolver.Schedule.defaults());
        resolver.onIndeterminate(new PendingAttempt(1, 1, "psp-a", "bank-a",
                PaymentMethod.UPI_COLLECT, Kind.TIMEOUT, T0, T0 + 30_000), T0 + 30_000);
        scheduler.runUntil(T0 + 100_000);

        assertThat(checks).containsExactly(new Check(T0 + 90_000, 1));
    }

    @Test
    void deferredChecksAreRetriedNotDropped() {
        StatusCheckGate gate = gate(Mode.ENFORCE, 1); // 0.5 checks/s, burst 1
        ScheduleResolver resolver = new ScheduleResolver(gate, scheduler, new SplittableRandom(1),
                ScheduleResolver.Schedule.defaults());
        for (long id = 1; id <= 20; id++) {
            resolver.onIndeterminate(pending(id, T0), T0 + 1_000);
        }
        scheduler.runUntil(T0 + 3 * 3_600_000L);

        assertThat(checks).hasSize(60); // 3 per attempt, all eventually sent
        assertThat(gate.deferred(Rule.TOKEN_BUCKET)).isPositive();
        assertThat(resolver.requested()).isGreaterThan(60);
        // first round: one check per 2 s from 90 s on
        assertThat(checks.get(19).time()).isEqualTo(T0 + 90_000 + 19 * 2_000);
    }

    @Test
    void scheduleResolverNeedsAnEnforcingGate() {
        assertThatThrownBy(() -> new ScheduleResolver(gate(Mode.BYPASS, 10), scheduler, new SplittableRandom(1),
                ScheduleResolver.Schedule.defaults())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void scheduleRejectsOverlappingJitter() {
        assertThatThrownBy(() -> new ScheduleResolver.Schedule(new long[] {90_000, 100_000}, new long[] {0, 20_000}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void naivePollerChecksEveryTenSecondsUntilResolvedAndIgnoresLimits() {
        StatusCheckGate gate = gate(Mode.BYPASS, 100);
        NaivePoller poller = NaivePoller.everyTenSeconds(gate, scheduler);
        poller.onIndeterminate(pending(1, T0), T0 + 1_000);
        scheduler.runUntil(T0 + 61_000);
        poller.onResolved(1, Outcome.SUCCESS, scheduler.now);
        scheduler.runUntil(T0 + 3_600_000);

        assertThat(checks).extracting(Check::time)
                .containsExactly(T0 + 11_000, T0 + 21_000, T0 + 31_000, T0 + 41_000, T0 + 51_000, T0 + 61_000);
        assertThat(gate.wouldBreak(Rule.MIN_DELAY)).isEqualTo(6);
        assertThat(gate.wouldBreak(Rule.PER_ATTEMPT_CAP)).isEqualTo(3);
    }

    @Test
    void naivePollerNeedsABypassGate() {
        assertThatThrownBy(() -> NaivePoller.everyTenSeconds(gate(Mode.ENFORCE, 10), scheduler))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
