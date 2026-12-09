package io.railguard.sim.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.routing.Decision;
import io.railguard.core.status.StatusCheckLimits;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.LocalCalendar;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Hand-built audit trails, one pass and one fail case per rule, each NPCI rule at its boundary. */
class AuditorTest {

    static final ZoneOffset IST = ZoneOffset.ofHoursMinutes(5, 30);
    static final StatusCheckLimits LIMITS = new StatusCheckLimits(90_000, 3, 7_200_000, 0.5, 2, 0.25);
    /** Bank 0: capacity 100/s (50 tokens/s, burst 100, peak cap 25). Bank 1: 20/s (10 tokens/s, burst 20, peak cap 5). */
    static final int[] CAPACITY = {100, 20};
    static final long OFF_PEAK = at("08:00:00");
    static final long PEAK = at("11:00:00");
    static final Outcome TECH = new Outcome.TechnicalDecline(DeclineCodes.UPI_CBS_OFFLINE);
    static final Outcome BUSINESS = new Outcome.BusinessDecline(DeclineCodes.UPI_INSUFFICIENT_FUNDS);
    static final Decision OK = decision("static", 1.0, "psp-a", "psp-a");

    static long at(String localTime) {
        return OffsetDateTime.parse("2025-09-01T" + localTime + "+05:30").toInstant().toEpochMilli();
    }

    static Decision decision(String policy, double propensity, String chosen, String... candidates) {
        return new Decision(policy, Stream.of(candidates).map(p -> new Decision.Candidate(p, 0.5)).toList(), chosen,
                propensity, "");
    }

    static Auditor auditor() {
        LocalCalendar calendar = new LocalCalendar(IST.getTotalSeconds(),
                List.of(new Scenario.PeakWindow("10:00", "13:00")));
        return new Auditor(LIMITS, CAPACITY, calendar, IST);
    }

    /** Attempt {@code id} of intent {@code intent}, number {@code n}, on bank 1 unless stated. */
    static void start(Auditor a, long t, long id, long intent, int n) {
        a.attemptStarted(t, id, intent, n, 0, 1, OK, TECH);
    }

    record Case(String name, Consumer<Auditor> trail, Invariant invariant, long expected) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Arguments> cases() {
        long t = OFF_PEAK;
        return Stream.of(
                // R1 / R2: cascade rules
                new Case("cascade after known technical decline", a -> {
                    start(a, t, 1, 1, 1);
                    a.outcomeKnown(t + 900, 1, TECH);
                    start(a, t + 1_000, 2, 1, 2);
                }, Invariant.R2, 0),
                new Case("retry after business decline", a -> {
                    start(a, t, 1, 1, 1);
                    a.outcomeKnown(t + 900, 1, BUSINESS);
                    start(a, t + 1_000, 2, 1, 2);
                }, Invariant.R1, 1),
                new Case("cascade while pending", a -> {
                    start(a, t, 1, 1, 1);
                    a.outcomeKnown(t + 900, 1, Outcome.PENDING);
                    start(a, t + 1_000, 2, 1, 2);
                }, Invariant.R2, 1),
                new Case("cascade after timeout", a -> {
                    start(a, t, 1, 1, 1);
                    a.outcomeKnown(t + 30_000, 1, Outcome.TIMEOUT);
                    start(a, t + 30_001, 2, 1, 2);
                }, Invariant.R2, 1),
                new Case("cascade before the response arrived", a -> {
                    start(a, t, 1, 1, 1);
                    start(a, t + 10, 2, 1, 2);
                    a.outcomeKnown(t + 900, 1, TECH);
                }, Invariant.R2, 1),
                new Case("new attempt after success", a -> {
                    start(a, t, 1, 1, 1);
                    a.outcomeKnown(t + 900, 1, Outcome.SUCCESS);
                    start(a, t + 1_000, 2, 1, 2);
                }, Invariant.R2, 1),
                new Case("cascade after a webhook reports technical decline", a -> {
                    start(a, t, 1, 1, 1);
                    a.outcomeKnown(t + 900, 1, Outcome.PENDING);
                    a.outcomeKnown(t + 200_000, 1, TECH);
                    start(a, t + 200_001, 2, 1, 2);
                }, Invariant.R2, 0),
                // R3: at most one success per intent (ground truth)
                new Case("two true successes, though the router was told the first failed", a -> {
                    a.attemptStarted(t, 1, 1, 1, 0, 1, OK, Outcome.SUCCESS);
                    a.outcomeKnown(t + 30_000, 1, TECH);
                    a.attemptStarted(t + 30_001, 2, 1, 2, 1, 1, OK, Outcome.SUCCESS);
                }, Invariant.R3, 1),
                new Case("one true success across attempts", a -> {
                    a.attemptStarted(t, 1, 1, 1, 0, 1, OK, TECH);
                    a.outcomeKnown(t + 900, 1, TECH);
                    a.attemptStarted(t + 1_000, 2, 1, 2, 1, 1, OK, Outcome.SUCCESS);
                }, Invariant.R3, 0),
                // R4: minimum delay
                new Case("check at 89.999 s", a -> {
                    start(a, t, 1, 1, 1);
                    a.statusCheck(t + 89_999, 1, false);
                }, Invariant.R4, 1),
                new Case("check at exactly 90 s", a -> {
                    start(a, t, 1, 1, 1);
                    a.statusCheck(t + 90_000, 1, false);
                }, Invariant.R4, 0),
                new Case("customer-initiated check before 90 s", a -> {
                    start(a, t, 1, 1, 1);
                    a.statusCheck(t + 30_000, 1, true);
                }, Invariant.R4, 1),
                // R4: three checks per attempt in any two hours
                new Case("fourth check inside two hours", a -> {
                    start(a, t, 1, 1, 1);
                    a.statusCheck(t + 90_000, 1, false);
                    a.statusCheck(t + 600_000, 1, false);
                    a.statusCheck(t + 3_600_000, 1, false);
                    a.statusCheck(t + 90_000 + 7_199_999, 1, false);
                }, Invariant.R4, 1),
                new Case("fourth check two hours after the first", a -> {
                    start(a, t, 1, 1, 1);
                    a.statusCheck(t + 90_000, 1, false);
                    a.statusCheck(t + 600_000, 1, false);
                    a.statusCheck(t + 3_600_000, 1, false);
                    a.statusCheck(t + 90_000 + 7_200_000, 1, false);
                }, Invariant.R4, 0),
                new Case("customer-initiated checks count toward the cap", a -> {
                    start(a, t, 1, 1, 1);
                    a.statusCheck(t + 90_000, 1, true);
                    a.statusCheck(t + 100_000, 1, true);
                    a.statusCheck(t + 110_000, 1, false);
                    a.statusCheck(t + 120_000, 1, true);
                }, Invariant.R4, 1),
                // R4: peak-hour cap on non-customer checks (bank 1: 5 per second)
                new Case("six non-customer checks in one peak second", a -> sameSecondChecks(a, PEAK, 6, false),
                        Invariant.R4, 1),
                new Case("five non-customer checks in one peak second", a -> sameSecondChecks(a, PEAK, 5, false),
                        Invariant.R4, 0),
                new Case("six non-customer checks in one off-peak second", a -> sameSecondChecks(a, OFF_PEAK, 6, false),
                        Invariant.R4, 0),
                new Case("six customer-initiated checks in one peak second", a -> sameSecondChecks(a, PEAK, 6, true),
                        Invariant.R4, 0),
                new Case("checks across a peak second boundary", a -> {
                    for (int i = 1; i <= 6; i++) {
                        start(a, PEAK - 100_000, i, i, 1);
                    }
                    for (int i = 1; i <= 3; i++) {
                        a.statusCheck(PEAK + 999, i, false);
                    }
                    for (int i = 4; i <= 6; i++) {
                        a.statusCheck(PEAK + 1_000, i, false);
                    }
                }, Invariant.R4, 0),
                new Case("check of an attempt that never started", a -> a.statusCheck(t, 99, false), Invariant.R4, 1),
                // R5: token bucket (bank 1: burst 20, refill 10 per second)
                new Case("burst of 20 checks", a -> sameSecondChecks(a, OFF_PEAK, 20, false), Invariant.R5, 0),
                new Case("burst of 21 checks", a -> sameSecondChecks(a, OFF_PEAK, 21, false), Invariant.R5, 1),
                new Case("customer checks also take tokens", a -> sameSecondChecks(a, OFF_PEAK, 21, true),
                        Invariant.R5, 1),
                new Case("21st check after one token refilled", a -> {
                    sameSecondChecks(a, OFF_PEAK, 20, false);
                    start(a, OFF_PEAK - 100_000, 21, 21, 1);
                    a.statusCheck(OFF_PEAK + 100, 21, false);
                }, Invariant.R5, 0),
                new Case("21st check 99 ms later", a -> {
                    sameSecondChecks(a, OFF_PEAK, 20, false);
                    start(a, OFF_PEAK - 100_000, 21, 21, 1);
                    a.statusCheck(OFF_PEAK + 99, 21, false);
                }, Invariant.R5, 1),
                new Case("bucket refills fully but no further", a -> {
                    sameSecondChecks(a, OFF_PEAK, 20, false);
                    for (int i = 21; i <= 41; i++) {
                        start(a, OFF_PEAK - 100_000, i, i, 1);
                    }
                    for (int i = 21; i <= 41; i++) {
                        a.statusCheck(OFF_PEAK + 3_600_000, i, false);
                    }
                }, Invariant.R5, 1),
                // R7: decisions
                new Case("valid decision", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, decision("p", 0.25, "psp-b",
                        "psp-a", "psp-b"), TECH), Invariant.R7, 0),
                new Case("propensity 0", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, decision("p", 0.0, "psp-a",
                        "psp-a"), TECH), Invariant.R7, 1),
                new Case("propensity above 1", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, decision("p", 1.5, "psp-a",
                        "psp-a"), TECH), Invariant.R7, 1),
                new Case("propensity NaN", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, decision("p", Double.NaN, "psp-a",
                        "psp-a"), TECH), Invariant.R7, 1),
                new Case("chosen not a candidate", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, decision("p", 1, "psp-c",
                        "psp-a", "psp-b"), TECH), Invariant.R7, 1),
                new Case("no candidates", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, decision("p", 1, "psp-a"), TECH),
                        Invariant.R7, 1),
                new Case("blank policy", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, decision(" ", 1, "psp-a", "psp-a"),
                        TECH), Invariant.R7, 1),
                new Case("no decision", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, null, TECH), Invariant.R7, 1),
                new Case("infinite score", a -> a.attemptStarted(t, 1, 1, 1, 0, 1, new Decision("p",
                        List.of(new Decision.Candidate("psp-a", Double.POSITIVE_INFINITY)), "psp-a", 1, ""), TECH),
                        Invariant.R7, 1),
                // R8
                new Case("ground truth read", a -> a.groundTruthRead(t, "successProbability"), Invariant.R8, 1))
                .map(Arguments::of);
    }

    /** {@code n} attempts on bank 1, created 100 s earlier, each checked once in the same millisecond. */
    static void sameSecondChecks(Auditor a, long time, int n, boolean customer) {
        for (int i = 1; i <= n; i++) {
            start(a, time - 100_000, i, i, 1);
        }
        for (int i = 1; i <= n; i++) {
            a.statusCheck(time, i, customer);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void auditsTrail(Case c) {
        Auditor auditor = auditor();
        c.trail().accept(auditor);
        AuditReport report = auditor.report();

        assertThat(report.count(c.invariant())).as(report.render()).isEqualTo(c.expected());
        long others = report.totalViolations() - report.count(c.invariant());
        assertThat(others).as("no other invariant fires\n" + report.render()).isZero();
    }

    @Test
    void cascadeFromTimeoutThatSucceededBreaksR2AndR3() {
        Auditor auditor = auditor();
        auditor.attemptStarted(OFF_PEAK, 1, 1, 1, 0, 1, OK, Outcome.SUCCESS);
        auditor.outcomeKnown(OFF_PEAK + 30_000, 1, Outcome.TIMEOUT);
        auditor.attemptStarted(OFF_PEAK + 30_001, 2, 1, 2, 1, 1, OK, Outcome.SUCCESS);
        AuditReport report = auditor.report();

        assertThat(report.count(Invariant.R2)).isEqualTo(1);
        assertThat(report.count(Invariant.R3)).isEqualTo(1);
        assertThat(report.totalViolations()).isEqualTo(2);
    }

    @Test
    void reportIsReadableAndKeepsFirstExamples() {
        Auditor auditor = auditor();
        for (int i = 1; i <= 8; i++) {
            auditor.attemptStarted(OFF_PEAK, i, i, 1, 0, 1, decision("p", 0, "psp-a", "psp-a"), TECH);
        }
        AuditReport report = auditor.report();
        String text = report.render();

        assertThat(report.passed()).isFalse();
        assertThat(report.count(Invariant.R7)).isEqualTo(8);
        assertThat(report.result(Invariant.R7).examples()).hasSize(AuditReport.EXAMPLES);
        assertThat(report.result(Invariant.R6).checked()).isFalse();
        assertThat(text).contains("audit FAILED: 8 violation(s)", "R7  8 violation(s)", "R6  not checked",
                "R7 examples (first 5 of 8)", "08:00:00.000  intent 1  attempt 1  propensity 0.0 is not in (0, 1]");
    }

    @Test
    void determinismIsCheckedByComparingHashes() {
        AuditReport clean = auditor().report();

        assertThat(clean.withDeterminism("abc", "abc").passed()).isTrue();
        assertThat(clean.withDeterminism("abc", "abc").result(Invariant.R6).checked()).isTrue();
        AuditReport broken = clean.withDeterminism("abc", "abd");
        assertThat(broken.count(Invariant.R6)).isEqualTo(1);
        assertThat(broken.render()).contains("rerun hash abd differs from abc");
    }
}
