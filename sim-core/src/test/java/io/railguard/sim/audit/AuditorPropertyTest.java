package io.railguard.sim.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.routing.Decision;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;

/**
 * Random compliant trails always pass the audit; one random mutation of a compliant trail (an early
 * check, a fourth check, a cascade on pending, a business retry, a zero propensity) is always caught
 * as the right invariant. Trails are built from a jqwik-chosen seed, so failures shrink and replay.
 */
class AuditorPropertyTest {

    sealed interface Event permits Start, Known, Check {
        long time();
    }

    record Start(long time, long attempt, long intent, int number, int bank, Decision decision, Outcome truth)
            implements Event {}

    record Known(long time, long attempt, Outcome outcome) implements Event {}

    record Check(long time, long attempt, boolean customer) implements Event {}

    enum Mutation { EARLY_CHECK, FOURTH_CHECK, CASCADE_ON_PENDING, BUSINESS_RETRY, ZERO_PROPENSITY }

    /** One intent's attempt 1 that went pending and was checked three times, for mutations to target. */
    record Pending(long attempt, long intent, long created, int bank) {}

    static final class Trail {
        final List<Event> events = new ArrayList<>();
        final List<Pending> pending = new ArrayList<>();
        final List<Start> business = new ArrayList<>();
        long nextAttempt = 1;
    }

    static Trail compliant(long seed, boolean peak) {
        SplittableRandom rng = new SplittableRandom(seed);
        Trail trail = new Trail();
        long base = peak ? AuditorTest.PEAK : AuditorTest.OFF_PEAK;
        int intents = 4 + rng.nextInt(60);
        for (int i = 0; i < intents; i++) {
            long intent = i + 1;
            long t0 = base + i * 10_000L;
            int bank = rng.nextInt(2);
            int kind = i < 4 ? i : rng.nextInt(4); // first four intents cover every kind
            long a1 = trail.nextAttempt++;
            switch (kind) {
                case 0 -> { // technical decline, cascade, success
                    trail.events.add(start(t0, a1, intent, 1, bank, AuditorTest.TECH));
                    trail.events.add(new Known(t0 + 1_000, a1, AuditorTest.TECH));
                    long a2 = trail.nextAttempt++;
                    trail.events.add(start(t0 + 2_000, a2, intent, 2, bank, Outcome.SUCCESS));
                    trail.events.add(new Known(t0 + 3_000, a2, Outcome.SUCCESS));
                }
                case 1 -> { // pending, three checks, resolved as technical decline, cascade
                    trail.events.add(start(t0, a1, intent, 1, bank, AuditorTest.TECH));
                    trail.events.add(new Known(t0 + 1_000, a1, Outcome.PENDING));
                    long[] at = {t0 + 90_000 + rng.nextInt(5_000), t0 + 600_000, t0 + 3_600_000};
                    for (long t : at) {
                        trail.events.add(new Check(t, a1, rng.nextInt(4) == 0));
                    }
                    trail.events.add(new Known(at[2], a1, AuditorTest.TECH));
                    trail.pending.add(new Pending(a1, intent, t0, bank));
                    long a2 = trail.nextAttempt++;
                    trail.events.add(start(at[2] + 1, a2, intent, 2, bank, Outcome.SUCCESS));
                }
                case 2 -> { // business decline, no retry
                    Start s = start(t0, a1, intent, 1, bank, AuditorTest.BUSINESS);
                    trail.events.add(s);
                    trail.events.add(new Known(t0 + 1_000, a1, AuditorTest.BUSINESS));
                    trail.business.add(s);
                }
                default -> { // immediate success
                    trail.events.add(start(t0, a1, intent, 1, bank, Outcome.SUCCESS));
                    trail.events.add(new Known(t0 + 1_000, a1, Outcome.SUCCESS));
                }
            }
        }
        return trail;
    }

    static Start start(long t, long attempt, long intent, int number, int bank, Outcome truth) {
        return new Start(t, attempt, intent, number, bank, AuditorTest.OK, truth);
    }

    static AuditReport audit(List<Event> events) {
        List<Event> sorted = new ArrayList<>(events);
        sorted.sort(Comparator.comparingLong(Event::time)); // stable: same-time events keep their order
        Auditor auditor = AuditorTest.auditor();
        for (Event e : sorted) {
            switch (e) {
                case Start s -> auditor.attemptStarted(s.time(), s.attempt(), s.intent(), s.number(), 0, s.bank(),
                        s.decision(), s.truth());
                case Known k -> auditor.outcomeKnown(k.time(), k.attempt(), k.outcome());
                case Check c -> auditor.statusCheck(c.time(), c.attempt(), c.customer());
            }
        }
        return auditor.report();
    }

    @Property(tries = 300)
    void compliantTrailsPass(@ForAll long seed, @ForAll boolean peak) {
        AuditReport report = audit(compliant(seed, peak).events);

        assertThat(report.passed()).as(report.render()).isTrue();
    }

    @Property(tries = 500)
    void anyInjectedViolationIsCaught(@ForAll long seed, @ForAll boolean peak, @ForAll Mutation mutation) {
        Trail trail = compliant(seed, peak);
        SplittableRandom rng = new SplittableRandom(~seed);
        Pending p = trail.pending.get(rng.nextInt(trail.pending.size()));
        Invariant expected;
        switch (mutation) {
            case EARLY_CHECK -> {
                trail.events.add(new Check(p.created() + rng.nextInt(90_000), p.attempt(), rng.nextBoolean()));
                expected = Invariant.R4;
            }
            case FOURTH_CHECK -> {
                trail.events.add(new Check(p.created() + 3_700_000 + rng.nextInt(3_000_000), p.attempt(), false));
                expected = Invariant.R4;
            }
            case CASCADE_ON_PENDING -> {
                trail.events.add(start(p.created() + 1_500 + rng.nextInt(3_000_000), trail.nextAttempt++, p.intent(),
                        3, p.bank(), AuditorTest.TECH));
                expected = Invariant.R2;
            }
            case BUSINESS_RETRY -> {
                Start b = trail.business.get(rng.nextInt(trail.business.size()));
                trail.events.add(start(b.time() + 1_500, trail.nextAttempt++, b.intent(), 2, b.bank(),
                        AuditorTest.TECH));
                expected = Invariant.R1;
            }
            default -> {
                int i = rng.nextInt(trail.events.size());
                while (!(trail.events.get(i) instanceof Start)) {
                    i = (i + 1) % trail.events.size();
                }
                Start s = (Start) trail.events.get(i);
                trail.events.set(i, new Start(s.time(), s.attempt(), s.intent(), s.number(), s.bank(),
                        AuditorTest.decision("p", 0.0, "psp-a", "psp-a"), s.truth()));
                expected = Invariant.R7;
            }
        }
        AuditReport report = audit(trail.events);

        assertThat(report.count(expected)).as(mutation + "\n" + report.render()).isPositive();
    }
}
