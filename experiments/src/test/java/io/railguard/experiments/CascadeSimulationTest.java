package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.health.CusumDetector;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.resolution.BudgetedResolver;
import io.railguard.core.routing.Decision;
import io.railguard.sim.audit.AuditReport;
import io.railguard.sim.audit.AuditTrail;
import io.railguard.sim.audit.Auditor;
import io.railguard.sim.audit.Invariant;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.world.Observation;
import io.railguard.sim.world.PaymentWorld;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.Test;

/**
 * Cascade safety in the simulator, end to end (DESIGN §5 R1–R3, §8.6): cascading routers built from
 * router-core, on holdout scenarios with random seeds, never retry a business decline, never cascade
 * from a pending or timed-out attempt, never charge an intent twice, and route a cascade only to an
 * untried PSP within the user's time budget. Each run is checked twice: by the auditor, and by an
 * independent observer of the world's audit trail and observation stream that shares no code with it.
 */
class CascadeSimulationTest {

    static final List<Scenario> HOLDOUT = ExperimentRunner.load(Path.of("..", "scenarios", "holdout"), 8_000);
    static final List<CusumDetector.Config> DETECTOR = List.of(CusumDetector.Config.of(0.05, 8));

    /** One attempt, as the world reported it. */
    record Started(long time, long attemptId, long intentId, int attemptNumber, int psp, Decision decision,
            Outcome trueOutcome) {}

    /** Forwards to the auditor and keeps every attempt start. */
    static final class Recording implements AuditTrail {
        final Auditor auditor;
        final List<Started> started = new ArrayList<>();

        Recording(Auditor auditor) {
            this.auditor = auditor;
        }

        @Override
        public void attemptStarted(long time, long attemptId, long intentId, int attemptNumber, int psp, int bank,
                Decision decision, Outcome trueOutcome) {
            started.add(new Started(time, attemptId, intentId, attemptNumber, psp, decision, trueOutcome));
            auditor.attemptStarted(time, attemptId, intentId, attemptNumber, psp, bank, decision, trueOutcome);
        }

        @Override
        public void outcomeKnown(long time, long attemptId, Outcome outcome) {
            auditor.outcomeKnown(time, attemptId, outcome);
        }

        @Override
        public void statusCheck(long time, long attemptId, boolean customerInitiated) {
            auditor.statusCheck(time, attemptId, customerInitiated);
        }

        @Override
        public void groundTruthRead(long time, String what) {
            auditor.groundTruthRead(time, what);
        }
    }

    /** The run's audit report and the number of cascades it made. */
    record Checked(AuditReport audit, long cascades, long intents) {}

    static Checked runAndCheck(Scenario scenario, String policy, long seed) {
        Policies.Spec spec = Policies.parse(policy);
        Policies.RouterSetup setup = Policies.RouterSetup.of(scenario);
        long micros = spec.budgeted() ? BudgetedResolver.microCreditsPerIntent(0.03 * 8_000, 8_000) : -1;
        Recording trail = new Recording(Auditor.forScenario(scenario));
        Map<Long, Outcome> responses = new HashMap<>();
        PaymentWorld world = new PaymentWorld(scenario, seed,
                Policies.factory(spec, setup, DETECTOR, DetectorSettings.PROBE_SHARE, micros, r -> {}),
                (Observation o) -> {
                    if (o.source() == Observation.Source.RESPONSE) {
                        responses.put(o.attemptId(), o.outcome());
                    }
                }, trail);
        world.run();

        Map<Long, List<Started>> byIntent = new HashMap<>();
        for (Started s : trail.started) {
            byIntent.computeIfAbsent(s.intentId(), k -> new ArrayList<>()).add(s);
        }
        long cascades = 0;
        for (List<Started> attempts : byIntent.values()) {
            long charges = attempts.stream().filter(s -> s.trueOutcome() instanceof Outcome.Success).count();
            assertThat(charges).as("successful charges of intent %d", attempts.getFirst().intentId())
                    .isLessThanOrEqualTo(1);
            assertThat(attempts.size()).isLessThanOrEqualTo(2);
            for (int i = 1; i < attempts.size(); i++) {
                cascades++;
                Started previous = attempts.get(i - 1);
                Started next = attempts.get(i);
                Outcome seen = responses.get(previous.attemptId());
                assertThat(seen).as("a cascade follows a synchronous technical decline only, not %s", seen)
                        .isInstanceOf(Outcome.TechnicalDecline.class);
                assertThat(next.attemptNumber()).isEqualTo(previous.attemptNumber() + 1);
                assertThat(next.psp()).isNotEqualTo(previous.psp());
                String previousPsp = setup.psps().get(previous.psp());
                assertThat(next.decision().candidates()).extracting(Decision.Candidate::psp)
                        .doesNotContain(previousPsp);
                assertThat(next.time() - attempts.getFirst().time()).isLessThanOrEqualTo(60_000);
            }
        }
        assertThat(world.metrics().cascadedIntents()).isEqualTo(cascades);
        return new Checked(trail.auditor.report(), cascades, world.intents());
    }

    @Provide
    Arbitrary<String> cascadingPolicies() {
        return Arbitraries.of("static+schedule+cascade", "ts+schedule+cascade", "ts-pa+schedule+cascade",
                "ts-pa-k0.5+schedule+cascade", "ts-elim+schedule+cascade", "ts-pa+voi+cascade");
    }

    @Provide
    Arbitrary<Scenario> scenarios() {
        return Arbitraries.of(HOLDOUT);
    }

    @Property(tries = 30)
    void cascadingNeverBreaksR1R2OrR3(@ForAll("cascadingPolicies") String policy, @ForAll("scenarios") Scenario s,
            @ForAll @LongRange(min = 1, max = 10_000) long seed) {
        Checked c = runAndCheck(s, policy, seed);
        for (Invariant inv : List.of(Invariant.R1, Invariant.R2, Invariant.R3)) {
            assertThat(c.audit().count(inv)).as(inv + "\n" + c.audit().render()).isZero();
        }
        assertThat(c.audit().passed()).as(c.audit().render()).isTrue();
    }

    static Scenario holdout(String name) {
        return HOLDOUT.stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void cascadesHappenWhenAPspFails() {
        // static routing sends everything to psp-c; the replay's incident declines on every PSP
        Checked c = runAndCheck(holdout("upi_2025_03_replay"), "static+schedule+cascade", 3);
        assertThat(c.audit().passed()).as(c.audit().render()).isTrue();
        assertThat(c.cascades()).as("the outage's technical declines cascade").isGreaterThan(20);
    }

    @Test
    void cascadeIsOptInAndRaisesSuccessAndFees() {
        Scenario outage = holdout("upi_2025_03_replay").withIntents(40_000);
        ExperimentRunner.Done plain = ExperimentRunner.runOne("holdout", outage, Policies.parse("static+schedule"), 3,
                new DetectorSettings(DETECTOR.getFirst(), DetectorSettings.PROBE_SHARE, "test"), null);
        ExperimentRunner.Done cascading = ExperimentRunner.runOne("holdout", outage,
                Policies.parse("static+schedule+cascade"), 3,
                new DetectorSettings(DETECTOR.getFirst(), DetectorSettings.PROBE_SHARE, "test"), null);
        assertThat(plain.failure()).isNull();
        assertThat(cascading.failure()).isNull();
        assertThat(plain.summary().cascadedIntents()).isZero();
        assertThat(plain.summary().attempts()).isEqualTo(plain.summary().intents());
        assertThat(cascading.summary().cascadedIntents()).isPositive();
        assertThat(cascading.summary().successes()).isGreaterThan(plain.summary().successes());
        assertThat(cascading.summary().feePerIntentPaise()).isGreaterThan(plain.summary().feePerIntentPaise());
    }
}
