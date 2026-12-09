package io.railguard.core.status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.status.StatusCheckGate.Bank;
import io.railguard.core.status.StatusCheckGate.CheckRequest;
import io.railguard.core.status.StatusCheckGate.Deferred;
import io.railguard.core.status.StatusCheckGate.Mode;
import io.railguard.core.status.StatusCheckGate.Result;
import io.railguard.core.status.StatusCheckGate.Rule;
import io.railguard.core.status.StatusCheckGate.Sent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Table tests: each NPCI rule and the token bucket at its boundary. */
class StatusCheckGateTest {

    static final StatusCheckLimits LIMITS = new StatusCheckLimits(90_000, 3, 7_200_000, 0.5, 2, 0.25);
    /** Day start, UTC; peak hours 10:00–13:00 with offset 0. */
    static final long DAY = 1_756_684_800_000L; // 2025-09-01T00:00:00Z
    static final long OFF_PEAK = DAY + 8 * 3_600_000L;
    static final long PEAK = DAY + 11 * 3_600_000L;
    static final PeakHours PEAK_HOURS = new PeakHours(0, List.of(new PeakHours.Window(600, 780)));

    /** Bank "big" has a large budget; "small" (capacity 4/s) has 2 tokens/s, burst 4, peak cap 1. */
    static final List<Bank> BANKS = List.of(new Bank("big", 1000), new Bank("small", 4));

    final List<Long> calls = new ArrayList<>();

    StatusCheckGate gate(Mode mode) {
        return new StatusCheckGate(LIMITS, BANKS, PEAK_HOURS, (id, customer) -> calls.add(id), mode);
    }

    static CheckRequest req(long attempt, String bank, long created, boolean customer) {
        return new CheckRequest(attempt, bank, created, customer);
    }

    @ParameterizedTest(name = "check {0} ms after creation -> sent {1}")
    @CsvSource({"0, false", "89999, false", "90000, true", "90001, true"})
    void minimumDelay(long age, boolean sent) {
        StatusCheckGate gate = gate(Mode.ENFORCE);

        Result r = gate.request(req(1, "big", OFF_PEAK, false), OFF_PEAK + age);

        assertThat(r instanceof Sent).isEqualTo(sent);
        if (!sent) {
            assertThat(r).isEqualTo(new Deferred(OFF_PEAK + 90_000, Set.of(Rule.MIN_DELAY)));
            assertThat(calls).isEmpty();
        } else {
            assertThat(calls).containsExactly(1L);
        }
    }

    @Test
    void minimumDelayAppliesToCustomerInitiatedChecks() {
        Result r = gate(Mode.ENFORCE).request(req(1, "big", OFF_PEAK, true), OFF_PEAK + 30_000);

        assertThat(r).isEqualTo(new Deferred(OFF_PEAK + 90_000, Set.of(Rule.MIN_DELAY)));
    }

    @Test
    void fourthCheckWithinTwoHoursIsDeferredUntilTheFirstLeavesTheWindow() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        long t1 = OFF_PEAK + 90_000;
        long t2 = OFF_PEAK + 600_000;
        long t3 = OFF_PEAK + 3_600_000;
        for (long t : new long[] {t1, t2, t3}) {
            assertThat(gate.request(req(1, "big", OFF_PEAK, false), t)).isInstanceOf(Sent.class);
        }

        Result fourth = gate.request(req(1, "big", OFF_PEAK, false), t3 + 1_000);
        Result justBefore = gate.request(req(1, "big", OFF_PEAK, false), t1 + 7_200_000 - 1);
        Result atBoundary = gate.request(req(1, "big", OFF_PEAK, false), t1 + 7_200_000);

        assertThat(fourth).isEqualTo(new Deferred(t1 + 7_200_000, Set.of(Rule.PER_ATTEMPT_CAP)));
        assertThat(justBefore).isInstanceOf(Deferred.class);
        assertThat(atBoundary).isInstanceOf(Sent.class);
        assertThat(gate.deferred(Rule.PER_ATTEMPT_CAP)).isEqualTo(2);
        assertThat(calls).hasSize(4);
    }

    @Test
    void customerInitiatedChecksCountTowardThePerAttemptCap() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        gate.request(req(1, "big", OFF_PEAK, true), OFF_PEAK + 90_000);
        gate.request(req(1, "big", OFF_PEAK, false), OFF_PEAK + 100_000);
        gate.request(req(1, "big", OFF_PEAK, true), OFF_PEAK + 110_000);

        Result r = gate.request(req(1, "big", OFF_PEAK, true), OFF_PEAK + 120_000);

        assertThat(r).isEqualTo(new Deferred(OFF_PEAK + 90_000 + 7_200_000, Set.of(Rule.PER_ATTEMPT_CAP)));
    }

    @Test
    void capIsPerAttempt() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        for (int k = 0; k < 3; k++) {
            gate.request(req(1, "big", OFF_PEAK, false), OFF_PEAK + 90_000 + k * 1_000);
        }

        assertThat(gate.request(req(2, "big", OFF_PEAK, false), OFF_PEAK + 95_000)).isInstanceOf(Sent.class);
    }

    @Test
    void forgetClearsAnAttemptsHistory() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        for (int k = 0; k < 3; k++) {
            gate.request(req(1, "big", OFF_PEAK, false), OFF_PEAK + 90_000 + k * 1_000);
        }
        gate.forget(1);

        assertThat(gate.request(req(1, "big", OFF_PEAK, false), OFF_PEAK + 100_000)).isInstanceOf(Sent.class);
    }

    @Test
    void peakCapLimitsNonCustomerChecksPerBankSecond() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        long created = PEAK - 100_000;
        long t = PEAK + 500;

        Result first = gate.request(req(1, "small", created, false), t);
        Result second = gate.request(req(2, "small", created, false), t + 499);
        Result nextSecond = gate.request(req(3, "small", created, false), PEAK + 1_000);

        assertThat(first).isInstanceOf(Sent.class);
        assertThat(second).isEqualTo(new Deferred(PEAK + 1_000, Set.of(Rule.PEAK_CAP)));
        assertThat(nextSecond).isInstanceOf(Sent.class);
    }

    @Test
    void customerInitiatedChecksAreExemptFromThePeakCapButTakeTokens() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        long created = PEAK - 100_000;
        gate.request(req(1, "small", created, false), PEAK);

        Result customer = gate.request(req(2, "small", created, true), PEAK + 1);

        assertThat(customer).isInstanceOf(Sent.class);
        // 2 of 4 tokens used; two more customer checks drain the bucket
        gate.request(req(3, "small", created, true), PEAK + 2);
        gate.request(req(4, "small", created, true), PEAK + 3);
        Result empty = gate.request(req(5, "small", created, true), PEAK + 4);
        assertThat(empty).isInstanceOf(Deferred.class);
        assertThat(((Deferred) empty).rules()).containsExactly(Rule.TOKEN_BUCKET);
    }

    @Test
    void peakCapDoesNotApplyOutsidePeakHours() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        long created = OFF_PEAK - 100_000;

        assertThat(gate.request(req(1, "small", created, false), OFF_PEAK)).isInstanceOf(Sent.class);
        assertThat(gate.request(req(2, "small", created, false), OFF_PEAK)).isInstanceOf(Sent.class);
    }

    @Test
    void peakWindowEdgesAreHalfOpen() {
        long tenAm = DAY + 10 * 3_600_000L;
        long onePm = DAY + 13 * 3_600_000L;

        assertThat(PEAK_HOURS.isPeak(tenAm - 1)).isFalse();
        assertThat(PEAK_HOURS.isPeak(tenAm)).isTrue();
        assertThat(PEAK_HOURS.isPeak(onePm - 1)).isTrue();
        assertThat(PEAK_HOURS.isPeak(onePm)).isFalse();
    }

    @Test
    void peakHoursUseTheLocalOffset() {
        PeakHours ist = new PeakHours(19_800, List.of(new PeakHours.Window(600, 780))); // +05:30
        long tenAmIst = DAY + 10 * 3_600_000L - 19_800_000L;

        assertThat(ist.isPeak(tenAmIst)).isTrue();
        assertThat(ist.isPeak(tenAmIst - 1)).isFalse();
    }

    @Test
    void tokenBucketStartsFullThenRefillsAtItsRate() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        long created = OFF_PEAK - 100_000;
        for (int k = 1; k <= 4; k++) {
            assertThat(gate.request(req(k, "small", created, false), OFF_PEAK)).isInstanceOf(Sent.class);
        }

        Result empty = gate.request(req(5, "small", created, false), OFF_PEAK);
        Result halfway = gate.request(req(5, "small", created, false), OFF_PEAK + 499);
        Result refilled = gate.request(req(5, "small", created, false), OFF_PEAK + 500);

        // 2 tokens per second: one token after 500 ms
        assertThat(empty).isEqualTo(new Deferred(OFF_PEAK + 500, Set.of(Rule.TOKEN_BUCKET)));
        assertThat(halfway).isEqualTo(new Deferred(OFF_PEAK + 500, Set.of(Rule.TOKEN_BUCKET)));
        assertThat(refilled).isInstanceOf(Sent.class);
    }

    @Test
    void bucketNeverHoldsMoreThanItsBurst() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        long created = OFF_PEAK - 100_000;
        gate.request(req(1, "small", created, false), OFF_PEAK);
        long later = OFF_PEAK + 3_600_000; // an hour of refill, capped at 4 tokens
        int sent = 0;
        for (int k = 2; k <= 10; k++) {
            if (gate.request(req(k, "small", created, false), later) instanceof Sent) {
                sent++;
            }
        }

        assertThat(sent).isEqualTo(4);
    }

    @Test
    void deferralNamesEveryRefusingRuleAndTheLatestTime() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        long created = PEAK + 50_000; // 50 s old at the request
        for (int k = 1; k <= 4; k++) {
            gate.request(req(k, "small", PEAK - 100_000, true), PEAK + 100_000);
        }

        Result r = gate.request(req(9, "small", created, false), PEAK + 100_000);

        assertThat(r).isEqualTo(new Deferred(created + 90_000,
                Set.of(Rule.MIN_DELAY, Rule.TOKEN_BUCKET)));
        assertThat(gate.deferred(Rule.MIN_DELAY)).isEqualTo(1);
        assertThat(gate.deferred(Rule.TOKEN_BUCKET)).isEqualTo(1);
    }

    @Test
    void bypassSendsEverythingAndCountsWhatWouldHaveBeenRefused() {
        StatusCheckGate gate = gate(Mode.BYPASS);
        long created = PEAK;

        for (int k = 0; k < 5; k++) {
            assertThat(gate.request(req(1, "small", created, false), created + 10_000 + k))
                    .isInstanceOf(Sent.class);
        }

        assertThat(calls).hasSize(5);
        assertThat(gate.sent()).isEqualTo(5);
        assertThat(gate.wouldBreak(Rule.MIN_DELAY)).isEqualTo(5);
        assertThat(gate.wouldBreak(Rule.PER_ATTEMPT_CAP)).isEqualTo(2);
        assertThat(gate.wouldBreak(Rule.PEAK_CAP)).isEqualTo(4);
        assertThat(gate.wouldBreak(Rule.TOKEN_BUCKET)).isEqualTo(1);
        assertThat(gate.deferred(Rule.MIN_DELAY)).isZero();
    }

    @Test
    void enforcingGateCountsNoWouldBeViolations() {
        StatusCheckGate gate = gate(Mode.ENFORCE);
        gate.request(req(1, "small", OFF_PEAK, false), OFF_PEAK);

        for (Rule rule : Rule.values()) {
            assertThat(gate.wouldBreak(rule)).isZero();
        }
    }

    @Test
    void unknownBankIsRejected() {
        assertThatThrownBy(() -> gate(Mode.ENFORCE).request(req(1, "nope", OFF_PEAK, false), OFF_PEAK))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void duplicateBankIsRejected() {
        assertThatThrownBy(() -> new StatusCheckGate(LIMITS, List.of(new Bank("a", 1), new Bank("a", 2)),
                PEAK_HOURS, (id, c) -> {}, Mode.ENFORCE)).isInstanceOf(IllegalArgumentException.class);
    }
}
