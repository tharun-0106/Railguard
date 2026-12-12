package io.railguard.experiments.ope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.health.CusumDetector;
import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.Decision;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.experiments.Policies;
import io.railguard.ope.log.LogRecord;
import io.railguard.ope.log.ResponseKind;
import io.railguard.sim.run.SimulationResult;
import io.railguard.sim.run.SimulationRunner;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.ScenarioLoader;
import io.railguard.sim.world.Observation;
import io.railguard.sim.world.ObservationListener;
import io.railguard.sim.world.SimRouter;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The decision log holds exactly what the router saw, and recording it changes nothing in the run. */
class DecisionLogTest {

    static final long T0 = 1_756_684_800_000L;
    static final Outcome TECH = new Outcome.TechnicalDecline(DeclineCodes.UPI_DEBIT_FAILED);
    static final List<CusumDetector.Config> DETECTORS = List.of(CusumDetector.Config.of(0.05, 8));

    static Scenario holdout(String name, long intents) {
        return new ScenarioLoader().load(Path.of("..", "scenarios", "holdout", name + ".yaml")).withIntents(intents);
    }

    static PaymentContext ctx(long id) {
        return new PaymentContext(id, PaymentMethod.UPI_INTENT, 10_000, 0, "bank-a", 12);
    }

    static Decision decision(String chosen, double propensity) {
        return new Decision("ts", List.of(new Decision.Candidate("psp-a", 0.9), new Decision.Candidate("psp-b", 0.8)),
                chosen, propensity, "test");
    }

    static Observation seen(long t, Observation.Source source, long intent, Outcome outcome) {
        return new Observation(t, source, 100 + intent, intent, 1, "psp-a", "bank-a", PaymentMethod.UPI_INTENT,
                outcome, source == Observation.Source.STATUS_CHECK
                        ? (outcome.isFinal() ? new StatusCheckResult.Resolved(outcome) : StatusCheckResult.STILL_PENDING)
                        : null);
    }

    @Test
    void recordsResponsesAndTheFirstFinalOutcomeLearned() {
        DecisionLog log = new DecisionLog();
        log.decided(ctx(1), decision("psp-a", 0.7), T0);
        log.decided(ctx(2), decision("psp-a", 0.7), T0 + 1);
        log.decided(ctx(3), decision("psp-a", 0.7), T0 + 2);
        log.observed(seen(T0 + 900, Observation.Source.RESPONSE, 1, Outcome.SUCCESS));
        // pending, a status check still pending, then a webhook, then a duplicate check
        log.observed(seen(T0 + 1_000, Observation.Source.RESPONSE, 2, Outcome.PENDING));
        log.observed(seen(T0 + 91_000, Observation.Source.STATUS_CHECK, 2, Outcome.PENDING));
        log.observed(seen(T0 + 200_000, Observation.Source.WEBHOOK, 2, TECH));
        log.observed(seen(T0 + 300_000, Observation.Source.STATUS_CHECK, 2, Outcome.SUCCESS));
        // timed out, the webhook was lost and nothing was checked: the router never learns it
        log.observed(seen(T0 + 30_002, Observation.Source.RESPONSE, 3, Outcome.TIMEOUT));

        List<LogRecord> records = log.records();

        assertThat(records).extracting(LogRecord::response)
                .containsExactly(ResponseKind.FINAL, ResponseKind.PENDING, ResponseKind.TIMEOUT);
        assertThat(records.get(0)).extracting(LogRecord::knownAt, LogRecord::outcome)
                .containsExactly(T0 + 900, Outcome.SUCCESS);
        assertThat(records.get(1)).extracting(LogRecord::respondedAt, LogRecord::knownAt, LogRecord::outcome)
                .containsExactly(T0 + 1_000, T0 + 200_000, TECH);
        assertThat(records.get(2)).extracting(LogRecord::knownAt, LogRecord::outcome)
                .containsExactly(LogRecord.NEVER, null);
        assertThat(records).extracting(LogRecord::candidates).allSatisfy(c -> assertThat(c).isSameAs(
                records.getFirst().candidates()));
        assertThat(records.getFirst()).extracting(LogRecord::chosen, LogRecord::propensity, LogRecord::decidedAt)
                .containsExactly("psp-a", 0.7, T0);
    }

    @Test
    void refusesASecondAttemptAndUnseenAttempts() {
        DecisionLog log = new DecisionLog();
        log.decided(ctx(1), decision("psp-a", 0.7), T0);

        assertThatThrownBy(() -> log.decided(ctx(1), decision("psp-b", 1.0), T0 + 5))
                .hasMessageContaining("no cascade");
        assertThatThrownBy(() -> log.observed(seen(T0, Observation.Source.RESPONSE, 9, Outcome.SUCCESS)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(log::records).hasMessageContaining("no PSP response");
    }

    @Test
    void recordingChangesNothingInTheRun() {
        Scenario s = holdout("pending_surge", 10_000);
        Policies.RouterSetup setup = Policies.RouterSetup.of(s);
        SimRouter.Factory plain = Policies.factory(Policies.parse("ts+schedule"), setup, DETECTORS, 0.05, r -> {});
        DecisionLog log = new DecisionLog();

        SimulationResult without = SimulationRunner.run(s, 3, plain, ObservationListener.NONE);
        SimulationResult with = SimulationRunner.run(s, 3, DecisionLog.recording(plain, log), ObservationListener.NONE);

        assertThat(with.resultsSha256()).isEqualTo(without.resultsSha256());
        assertThat(with.audit().passed()).isTrue();
        List<LogRecord> records = log.records();
        long intents = 0;
        for (int m = 0; m < with.metrics().minutes(); m++) {
            for (int k = 0; k < with.metrics().methods(); k++) {
                for (int b = 0; b < with.metrics().banks(); b++) {
                    intents += with.metrics().intents(m, k, b);
                }
            }
        }
        assertThat(records).hasSize((int) intents);
        assertThat(records).allSatisfy(r -> assertThat(r.propensity()).isPositive());
        assertThat(records.stream().filter(r -> r.response().indeterminate()).count())
                .isEqualTo(with.metrics().indeterminateAttempts());
    }
}
