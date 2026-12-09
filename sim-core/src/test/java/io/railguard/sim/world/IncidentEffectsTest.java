package io.railguard.sim.world;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import io.railguard.sim.time.VirtualClock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Each incident effect, measured in a small world inside and outside the incident window (14:00–15:00). */
class IncidentEffectsTest {

    static final long SEED = 3;
    static final String ALL_PSPS = "[psp-a, psp-b, psp-c, psp-d]";
    static final String ALL_BANKS = "[bank-a, bank-b, bank-c, bank-d, bank-e, bank-f, bank-g, bank-h]";
    static final String ALL_METHODS = "[UPI_INTENT, UPI_COLLECT, CARD, NETBANKING]";
    static final long FROM = at("14:00:00");
    static final long TO = at("15:00:00");

    static long at(String localTime) {
        return OffsetDateTime.parse("2025-09-01T" + localTime + "+05:30").toInstant().toEpochMilli();
    }

    static Scenario with(String psps, String banks, String methods, String effects) {
        return TestScenarios.baselineWith("incidents: []", "incidents:\n"
                + "  - { name: x, psps: " + psps + ", banks: " + banks + ", methods: " + methods + ",\n"
                + "      at: \"2025-09-01T14:00:00+05:30\", durationMinutes: 60,\n"
                + "      shape: { type: STEP, rampUpMinutes: 0, rampDownMinutes: 0, periodMinutes: 0, dutyCycle: 1.0 },\n"
                + "      effects: " + effects + " }\n");
    }

    /** Responses and starts of a psp-a-only run, split by window. */
    static final class Split {
        final Map<Boolean, List<Observation>> responses = new HashMap<>();
        final Map<Long, Long> createdAt = new HashMap<>();
        final RecordingTrail trail = new RecordingTrail();

        Split(Scenario scenario) {
            responses.put(true, new ArrayList<>());
            responses.put(false, new ArrayList<>());
            AuditTrailTee tee = new AuditTrailTee(trail, createdAt);
            new PaymentWorld(scenario, SEED, FixedPspRouter.factory("psp-a"), o -> {
                if (o.source() == Observation.Source.RESPONSE) {
                    long created = createdAt.get(o.attemptId());
                    if (created < scenario.endMillis()) {
                        responses.get(created >= FROM && created < TO).add(o);
                    }
                }
            }, tee).run();
        }

        double share(boolean inside, Class<? extends Outcome> kind) {
            List<Observation> list = responses.get(inside);
            return list.stream().filter(o -> kind.isInstance(o.outcome())).count() / (double) list.size();
        }
    }

    /** Records attempt creation times for the split. */
    record AuditTrailTee(RecordingTrail trail, Map<Long, Long> createdAt) implements io.railguard.sim.audit.AuditTrail {
        @Override
        public void attemptStarted(long time, long attemptId, long intentId, int attemptNumber, int psp, int bank,
                io.railguard.core.routing.Decision decision, Outcome trueOutcome) {
            createdAt.put(attemptId, time);
            trail.attemptStarted(time, attemptId, intentId, attemptNumber, psp, bank, decision, trueOutcome);
        }

        @Override
        public void outcomeKnown(long time, long attemptId, Outcome outcome) {}

        @Override
        public void statusCheck(long time, long attemptId, boolean customerInitiated) {}

        @Override
        public void groundTruthRead(long time, String what) {}
    }

    @Test
    void pspTechnicalDeclinesRiseInsideTheWindowOnly() {
        Split s = new Split(with("[psp-a]", ALL_BANKS, ALL_METHODS, "{ PSP_TECH_DECLINE_ADD: 0.3 }")
                .withIntents(200_000));
        double outside = s.share(false, Outcome.TechnicalDecline.class);

        assertThat(outside).isLessThan(0.02);
        assertThat(s.share(true, Outcome.TechnicalDecline.class) - outside).isCloseTo(0.3, within(0.02));
    }

    @Test
    void timeoutsAndLatencyRise() {
        Split s = new Split(with("[psp-a]", ALL_BANKS, ALL_METHODS, "{ TIMEOUT_ADD: 0.1, LATENCY_MULTIPLIER: 5.0 }")
                .withIntents(200_000));

        assertThat(s.share(true, Outcome.Timeout.class) - s.share(false, Outcome.Timeout.class))
                .isCloseTo(0.1, within(0.015));
        assertThat(medianLatency(s, true) / medianLatency(s, false)).isCloseTo(5.0, within(0.5));
    }

    @Test
    void pendingSurgeGoesPendingAndMostlyFailsSlowly() {
        Split s = new Split(with("[psp-a]", ALL_BANKS, "[UPI_INTENT, UPI_COLLECT]",
                "{ PENDING_ADD: 0.3, PENDING_SUCCESS: 0.1 }").withIntents(200_000));
        double pendingInside = s.share(true, Outcome.Pending.class);

        assertThat(pendingInside - s.share(false, Outcome.Pending.class)).isCloseTo(0.3 * 0.70, within(0.03));
        long pendingIds = s.responses.get(true).stream().filter(o -> o.outcome() instanceof Outcome.Pending).count();
        long pendingSucceeded = s.trail.started.stream()
                .filter(st -> st.time() >= FROM && st.time() < TO && st.trueOutcome() instanceof Outcome.Success)
                .filter(st -> s.responses.get(true).stream().anyMatch(
                        o -> o.attemptId() == st.attemptId() && o.outcome() instanceof Outcome.Pending))
                .count();
        assertThat(pendingSucceeded / (double) pendingIds).isCloseTo(0.1, within(0.03));
    }

    @Test
    void arrivalMultiplierAddsTrafficInsideTheWindow() {
        Scenario rush = with(ALL_PSPS, ALL_BANKS, ALL_METHODS, "{ ARRIVAL_MULTIPLIER: 2.5 }").withIntents(200_000);
        Scenario calm = TestScenarios.baseline().withIntents(200_000);

        double rushIn = new ArrivalProcess(rush, LocalCalendar.of(rush), null).expectedCountUntil(TO - rush.startMillis())
                - new ArrivalProcess(rush, LocalCalendar.of(rush), null).expectedCountUntil(FROM - rush.startMillis());
        double calmIn = new ArrivalProcess(calm, LocalCalendar.of(calm), null).expectedCountUntil(TO - calm.startMillis())
                - new ArrivalProcess(calm, LocalCalendar.of(calm), null).expectedCountUntil(FROM - calm.startMillis());
        double rushOut = new ArrivalProcess(rush, LocalCalendar.of(rush), null).expectedCountUntil(FROM - rush.startMillis());
        double calmOut = new ArrivalProcess(calm, LocalCalendar.of(calm), null).expectedCountUntil(FROM - calm.startMillis());

        assertThat(rushIn / calmIn).isCloseTo(2.5, within(1e-9));
        assertThat(rushOut).isCloseTo(calmOut, within(1e-6));
        Split s = new Split(rush);
        assertThat(s.responses.get(true).size() / calmIn).isCloseTo(2.5, within(0.15));
    }

    @Test
    void statusApiCapacityShrinksForTheAffectedBank() {
        Scenario s = with(ALL_PSPS, "[bank-c]", ALL_METHODS, "{ STATUS_API_CAPACITY_MULTIPLIER: 0.2 }");
        VirtualClock clock = new VirtualClock(FROM + 500);
        StatusApi api = new StatusApi(s.banks(), s.statusApiOverload(), IncidentSchedule.of(s), clock);
        for (int id = 1; id <= 13; id++) {
            Attempt a = new Attempt(id, id, 1, 0, 2, io.railguard.core.payment.PaymentMethod.UPI_INTENT, 0, 1_000,
                    FROM - 100_000);
            a.respondAt = FROM - 99_000;
            a.response = Outcome.PENDING;
            a.trueOutcome = Outcome.SUCCESS;
            a.resolvedAt = FROM;
            api.register(a);
        }
        // bank-c capacity 60/s, x0.2 = 12/s during the incident
        List<StatusCheckResult> results = new ArrayList<>();
        for (int id = 1; id <= 13; id++) {
            results.add(api.check(id));
        }

        assertThat(results.subList(0, 12)).allMatch(r -> r instanceof StatusCheckResult.Resolved);
        assertThat(results.get(12)).isEqualTo(StatusCheckResult.UNAVAILABLE);
        assertThat(api.isOverloaded(2)).isTrue();
    }

    private static double medianLatency(Split s, boolean inside) {
        double[] latencies = s.responses.get(inside).stream()
                .filter(o -> !(o.outcome() instanceof Outcome.Timeout))
                .mapToDouble(o -> o.timeMillis() - s.createdAt.get(o.attemptId()))
                .sorted().toArray();
        return latencies[latencies.length / 2];
    }
}
