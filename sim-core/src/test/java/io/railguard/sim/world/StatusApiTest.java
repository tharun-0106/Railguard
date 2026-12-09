package io.railguard.sim.world;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import io.railguard.sim.time.VirtualClock;
import org.junit.jupiter.api.Test;

class StatusApiTest {

    private static final long T0 = 1_000_000;
    private static final int BANK_H = 7; // capacity 20/s in the baseline

    private final Scenario scenario = TestScenarios.baseline();
    private final VirtualClock clock = new VirtualClock(T0);
    private final StatusApi api = new StatusApi(scenario.banks(), scenario.statusApiOverload(), clock);
    private long nextId = 1;

    private Attempt pending(int bank, long resolvedAt, Outcome trueOutcome) {
        long id = nextId++;
        var a = new Attempt(id, id, 1, 0, bank, PaymentMethod.UPI_INTENT, 0, 10_000, T0);
        a.respondAt = T0;
        a.response = Outcome.PENDING;
        a.trueOutcome = trueOutcome;
        a.resolvedAt = resolvedAt;
        api.register(a);
        return a;
    }

    @Test
    void returnsStillPendingUntilResolvedThenTheTrueOutcome() {
        Attempt a = pending(0, T0 + 90_000, Outcome.SUCCESS);
        var decline = new Outcome.TechnicalDecline(DeclineCodes.UPI_CBS_OFFLINE);
        Attempt b = pending(0, T0 + 30_000, decline);

        assertThat(api.check(a.id())).isEqualTo(StatusCheckResult.STILL_PENDING);
        clock.advanceTo(T0 + 89_999);
        assertThat(api.check(a.id())).isEqualTo(StatusCheckResult.STILL_PENDING);
        assertThat(api.check(b.id())).isEqualTo(new StatusCheckResult.Resolved(decline));
        clock.advanceTo(T0 + 90_000);
        assertThat(api.check(a.id())).isEqualTo(new StatusCheckResult.Resolved(Outcome.SUCCESS));
        assertThat(api.calls(0)).isEqualTo(4);
        assertThat(api.refused(0)).isZero();
    }

    @Test
    void callsOverCapacityAreRefusedAndOverloadTheBank() {
        int capacity = scenario.banks().get(BANK_H).statusApiCapacityPerSecond();
        Attempt a = pending(BANK_H, T0 + 1_000_000, Outcome.SUCCESS);

        for (int i = 0; i < capacity; i++) {
            assertThat(api.check(a.id())).isEqualTo(StatusCheckResult.STILL_PENDING);
        }
        assertThat(api.isOverloaded(BANK_H)).isFalse();

        assertThat(api.check(a.id())).isEqualTo(StatusCheckResult.UNAVAILABLE);
        assertThat(api.isOverloaded(BANK_H)).isTrue();
        assertThat(api.isOverloaded(0)).as("other banks unaffected").isFalse();
        assertThat(api.refused(BANK_H)).isEqualTo(1);
        assertThat(api.peakCallsPerSecond(BANK_H)).isEqualTo(capacity + 1);

        long duration = scenario.statusApiOverload().durationMs();
        clock.advanceTo(T0 + duration - 1);
        assertThat(api.isOverloaded(BANK_H)).isTrue();
        clock.advanceTo(T0 + duration);
        assertThat(api.isOverloaded(BANK_H)).as("recovers after the overload window").isFalse();
    }

    @Test
    void capacityIsPerSecond() {
        int capacity = scenario.banks().get(BANK_H).statusApiCapacityPerSecond();
        Attempt a = pending(BANK_H, T0 + 1_000_000, Outcome.SUCCESS);

        for (int second = 0; second < 5; second++) {
            clock.advanceTo(T0 + second * 1_000L);
            for (int i = 0; i < capacity; i++) {
                assertThat(api.check(a.id())).isNotEqualTo(StatusCheckResult.UNAVAILABLE);
            }
        }

        assertThat(api.refused(BANK_H)).isZero();
        assertThat(api.isOverloaded(BANK_H)).isFalse();
        assertThat(api.calls(BANK_H)).isEqualTo(5L * capacity);
    }

    @Test
    void repeatedOverloadExtendsTheWindow() {
        int capacity = scenario.banks().get(BANK_H).statusApiCapacityPerSecond();
        Attempt a = pending(BANK_H, T0 + 1_000_000, Outcome.SUCCESS);
        long duration = scenario.statusApiOverload().durationMs();

        for (int i = 0; i <= capacity; i++) {
            api.check(a.id());
        }
        clock.advanceTo(T0 + 60_000);
        for (int i = 0; i <= capacity; i++) {
            api.check(a.id());
        }

        clock.advanceTo(T0 + duration + 59_999);
        assertThat(api.isOverloaded(BANK_H)).isTrue();
        clock.advanceTo(T0 + duration + 60_000);
        assertThat(api.isOverloaded(BANK_H)).isFalse();
    }

    @Test
    void unknownAttemptsAreRejected() {
        assertThatThrownBy(() -> api.check(42)).isInstanceOf(IllegalArgumentException.class);
    }
}
