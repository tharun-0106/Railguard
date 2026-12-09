package io.railguard.sim.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import io.railguard.sim.world.Observation;
import io.railguard.sim.world.ObservationListener;
import io.railguard.sim.world.PaymentWorld;
import io.railguard.sim.world.SimRouter;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Deliberately broken routers run through the real simulator; the auditor must catch each violation,
 * and only that kind. A compliant router that cascades and checks must come out clean, so the
 * auditor has no false positives on legitimate behaviour.
 */
class InjectedViolationTest {

    static final long SEED = 11;
    static final Scenario SCENARIO = TestScenarios.baseline().withIntents(100_000);

    static SimulationResult run(SimRouter.Factory router) {
        return SimulationRunner.run(SCENARIO, SEED, router, ObservationListener.NONE);
    }

    static void assertOnly(AuditReport report, Set<Invariant> expected) {
        for (Invariant inv : Invariant.values()) {
            if (expected.contains(inv)) {
                assertThat(report.count(inv)).as(inv + " should be caught\n" + report.render()).isPositive();
            } else {
                assertThat(report.count(inv)).as(inv + " should be clean\n" + report.render()).isZero();
            }
        }
    }

    @Test
    void compliantRouterThatCascadesAndChecksIsClean() {
        SimulationResult result = run((ids, rngs) -> new TestRouters.Compliant(ids));

        assertThat(result.attempts()).as("cascades happened").isGreaterThan(result.intents());
        assertThat(result.statusChecks()).as("status checks happened").isPositive();
        assertOnly(result.audit(), Set.of());
        assertThat(result.requireClean()).isSameAs(result);
    }

    @Test
    void businessDeclineRetryIsCaughtAsR1() {
        SimulationResult result = run((ids, rngs) -> new TestRouters.BusinessRetry(ids));

        assertOnly(result.audit(), EnumSet.of(Invariant.R1));
        assertThat(result.audit().result(Invariant.R1).examples().getFirst().reason()).contains("business-declined");
    }

    @Test
    void cascadeOnPendingOrTimeoutIsCaughtAsR2AndDoubleChargesAsR3() {
        SimulationResult result = run((ids, rngs) -> new TestRouters.CascadeOnIndeterminate(ids));

        assertOnly(result.audit(), EnumSet.of(Invariant.R2, Invariant.R3));
        assertThat(result.audit().result(Invariant.R2).examples().getFirst().reason()).contains("indeterminate");
    }

    @Test
    void checkBefore90SecondsIsCaughtAsR4() {
        SimulationResult result = run((ids, rngs) -> new TestRouters.EarlyCheck(ids));

        assertOnly(result.audit(), EnumSet.of(Invariant.R4));
        assertThat(result.audit().result(Invariant.R4).examples())
                .allSatisfy(v -> assertThat(v.reason()).contains("minimum 90.000 s"));
        assertThat(result.audit().count(Invariant.R4)).isEqualTo(result.statusChecks());
    }

    @Test
    void fourthCheckWithinTwoHoursIsCaughtAsR4() {
        Map<Long, Integer> checksPerAttempt = new HashMap<>();
        SimulationResult result = SimulationRunner.run(SCENARIO, SEED, (ids, rngs) -> new TestRouters.TooManyChecks(ids),
                o -> {
                    if (o.source() == Observation.Source.STATUS_CHECK) {
                        checksPerAttempt.merge(o.attemptId(), 1, Integer::sum);
                    }
                });

        assertOnly(result.audit(), EnumSet.of(Invariant.R4));
        assertThat(result.audit().result(Invariant.R4).examples())
                .allSatisfy(v -> assertThat(v.reason()).contains("check number 4"));
        long fourthChecks = checksPerAttempt.values().stream().filter(n -> n == 4).count();
        assertThat(fourthChecks).isPositive();
        assertThat(result.audit().count(Invariant.R4)).isEqualTo(fourthChecks);
    }

    @Test
    void checkStormIsCaughtAsR5() {
        SimulationResult result = run((ids, rngs) -> new TestRouters.Storm(ids, 400));

        assertThat(result.audit().count(Invariant.R5)).as(result.audit().render()).isPositive();
        for (Invariant inv : EnumSet.of(Invariant.R1, Invariant.R2, Invariant.R3, Invariant.R7, Invariant.R8)) {
            assertThat(result.audit().count(inv)).isZero();
        }
        assertThat(result.audit().result(Invariant.R5).examples().getFirst().reason()).contains("token bucket empty");
    }

    @Test
    void zeroPropensityIsCaughtAsR7() {
        SimulationResult result = run((ids, rngs) -> new TestRouters.ZeroPropensity(ids));

        assertOnly(result.audit(), EnumSet.of(Invariant.R7));
        assertThat(result.audit().count(Invariant.R7)).isEqualTo(result.attempts());
    }

    @Test
    void readingGroundTruthDuringTheRunIsCaughtAsR8AndYieldsNothing() {
        Auditor auditor = Auditor.forScenario(SCENARIO);
        PaymentWorld[] world = new PaymentWorld[1];
        TestRouters.GroundTruthPeek[] router = new TestRouters.GroundTruthPeek[1];
        world[0] = new PaymentWorld(SCENARIO.withIntents(5_000), SEED, (ids, rngs) -> router[0] =
                new TestRouters.GroundTruthPeek(ids, () -> world[0].groundTruth().successProbability(
                        "psp-a", PaymentMethod.UPI_INTENT, 0, "bank-a", world[0].simulation().now())),
                ObservationListener.NONE, auditor);
        world[0].run();

        assertOnly(auditor.report(), EnumSet.of(Invariant.R8));
        assertThat(router[0].seen).containsExactly(Double.NaN);
        assertThat(world[0].groundTruth().successProbability(
                "psp-a", PaymentMethod.UPI_INTENT, 0, "bank-a", SCENARIO.startMillis())).isBetween(0.0, 1.0);
        assertThat(auditor.report().count(Invariant.R8)).isEqualTo(1);
    }

    @Test
    void requireCleanFailsWithTheReadableReport() {
        SimulationResult result = run((ids, rngs) -> new TestRouters.BusinessRetry(ids));

        assertThatThrownBy(result::requireClean)
                .isInstanceOf(AuditFailedException.class)
                .hasMessageContaining("audit FAILED")
                .hasMessageContaining("R1  ")
                .hasMessageContaining("R1 examples");
    }
}
