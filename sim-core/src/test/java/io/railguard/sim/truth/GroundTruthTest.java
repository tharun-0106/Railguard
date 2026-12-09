package io.railguard.sim.truth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import io.railguard.sim.world.FixedPspRouter;
import io.railguard.sim.world.ObservationListener;
import io.railguard.sim.world.PaymentWorld;
import io.railguard.sim.world.RecordingTrail;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

class GroundTruthTest {

    static final long SEED = 5;
    static final String ALL_BANKS = "[bank-a, bank-b, bank-c, bank-d, bank-e, bank-f, bank-g, bank-h]";
    static final String ALL_METHODS = "[UPI_INTENT, UPI_COLLECT, CARD, NETBANKING]";
    static final Scenario OUTAGE = TestScenarios.baselineWith("incidents: []", "incidents:\n"
            + "  - { name: outage, psps: [psp-a], banks: " + ALL_BANKS + ", methods: " + ALL_METHODS + ",\n"
            + "      at: \"2025-09-01T14:00:00+05:30\", durationMinutes: 60,\n"
            + "      shape: { type: STEP, rampUpMinutes: 0, rampDownMinutes: 0, periodMinutes: 0, dutyCycle: 1.0 },\n"
            + "      effects: { PSP_TECH_DECLINE_ADD: 0.4 } }\n").withIntents(300_000);

    static long at(String localTime) {
        return OffsetDateTime.parse("2025-09-01T" + localTime + "+05:30").toInstant().toEpochMilli();
    }

    record Run(PaymentWorld world, RecordingTrail trail) {}

    static Run run(Scenario scenario) {
        RecordingTrail trail = new RecordingTrail();
        PaymentWorld world = new PaymentWorld(scenario, SEED, FixedPspRouter.factory("psp-a"),
                ObservationListener.NONE, trail);
        world.run();
        return new Run(world, trail);
    }

    @Test
    void groundTruthMatchesRealisedOutcomesInsideAndOutsideAnIncident() {
        Run r = run(OUTAGE);
        GroundTruth truth = r.world().groundTruth();
        long from = at("14:00:00");
        long to = at("15:00:00");

        double[] inside = new double[3]; // attempts, realised successes, expected successes
        double[] outside = new double[3];
        for (RecordingTrail.Started s : r.trail().started) {
            if (s.time() >= OUTAGE.endMillis()) {
                continue;
            }
            double[] acc = s.time() >= from && s.time() < to ? inside : outside;
            acc[0]++;
            acc[1] += s.trueOutcome() instanceof Outcome.Success ? 1 : 0;
            acc[2] += truth.pspSuccessProbability("psp-a", s.time());
        }

        assertThat(inside[0]).isGreaterThan(10_000);
        assertThat(inside[1] / inside[0]).isCloseTo(inside[2] / inside[0], within(0.01));
        assertThat(outside[1] / outside[0]).isCloseTo(outside[2] / outside[0], within(0.003));
        assertThat(outside[2] / outside[0] - inside[2] / inside[0]).isCloseTo(0.4, within(0.02));
    }

    @Test
    void incidentLowersOnlyTheAffectedPspAndChangesTheBestPsp() {
        GroundTruth truth = run(OUTAGE.withIntents(20_000)).world().groundTruth();
        long during = at("14:30:00");
        long before = at("13:30:00");

        assertThat(truth.pspSuccessProbability("psp-a", before) - truth.pspSuccessProbability("psp-a", during))
                .isCloseTo(0.4, within(0.02));
        assertThat(truth.successProbability("psp-b", PaymentMethod.UPI_INTENT, 0, "bank-a", during))
                .isEqualTo(truth.successProbability("psp-b", PaymentMethod.UPI_INTENT, 0, "bank-a", at("16:30:00")));
        assertThat(truth.bestPsp(PaymentMethod.UPI_INTENT, 1, "bank-c", during)).isNotEqualTo("psp-a");
        assertThat(truth.successProbability("psp-a", PaymentMethod.UPI_INTENT, 1, "bank-c", before))
                .isBetween(0.85, 1.0);
    }

    @Test
    void sameSeedGivesTheSameGroundTruth() {
        Scenario small = OUTAGE.withIntents(5_000);

        assertThat(run(small).world().groundTruth()).isEqualTo(run(small).world().groundTruth());
    }

    @Test
    void timesOutsideTheArrivalWindowAreRejected() {
        GroundTruth truth = run(OUTAGE.withIntents(1_000)).world().groundTruth();

        assertThatThrownBy(() -> truth.pspSuccessProbability("psp-a", OUTAGE.endMillis()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> truth.pspSuccessProbability("psp-z", OUTAGE.startMillis()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
