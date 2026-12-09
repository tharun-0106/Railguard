package io.railguard.sim.world;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.routing.Decision;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.TestScenarios;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class PaymentWorldTest {

    private static final long SEED = 2025;
    private final Scenario scenario = TestScenarios.baseline().withIntents(50_000);

    /** World whose listener can reach the world itself (e.g. to call its status API). */
    private static PaymentWorld world(Scenario scenario, long seed, Consumer<Observation> onObservation) {
        return new PaymentWorld(scenario, seed, UniformRouter.factory(), onObservation::accept);
    }

    @Test
    void observationsArriveInTimeOrderWithOneResponsePerAttempt() {
        List<Observation> seen = new ArrayList<>();
        PaymentWorld world = world(scenario, SEED, seen::add);
        world.run();

        Map<Long, Observation> responses = new HashMap<>();
        Map<Long, Observation> webhooks = new HashMap<>();
        long previous = Long.MIN_VALUE;
        for (Observation o : seen) {
            assertThat(o.timeMillis()).isGreaterThanOrEqualTo(previous);
            previous = o.timeMillis();
            switch (o.source()) {
                case RESPONSE -> assertThat(responses.put(o.attemptId(), o)).as("one response per attempt").isNull();
                case WEBHOOK -> {
                    assertThat(webhooks.put(o.attemptId(), o)).as("at most one webhook").isNull();
                    Observation response = responses.get(o.attemptId());
                    assertThat(response).as("webhook after the response").isNotNull();
                    assertThat(response.outcome().isFinal()).as("webhooks only for indeterminate attempts").isFalse();
                    assertThat(o.outcome().isFinal()).isTrue();
                    assertThat(o.bank()).isEqualTo(response.bank());
                    assertThat(o.psp()).isEqualTo(response.psp());
                }
            }
        }
        assertThat(responses).hasSize((int) world.intents());
        assertThat(world.intents()).isBetween(49_000L, 51_000L);
        assertThat(world.simulation().clock().nowMillis()).isGreaterThan(scenario.endMillis());
    }

    @Test
    void aboutNinetyPercentOfWebhooksAreDeliveredAndTheRestAreLost() {
        PaymentWorld world = world(scenario, SEED, o -> {});
        world.run();
        CalibrationStats stats = world.stats();

        long indeterminate = stats.total(CalibrationStats.Kind.PENDING) + stats.total(CalibrationStats.Kind.TIMEOUT);
        assertThat(stats.webhooksSent() + stats.webhooksLost()).isEqualTo(indeterminate);
        assertThat(stats.webhooksLost()).isPositive();
        assertThat(stats.webhooksSent() / (double) indeterminate).isCloseTo(0.9, within(0.03));
        assertThat(stats.webhooksDelivered()).isBetween(stats.webhooksSent() * 9 / 10, stats.webhooksSent());
    }

    @Test
    void statusChecksRevealTrueOutcomesIncludingThoseWhoseWebhookWasLost() {
        // Check every pending attempt three hours after its response, long after most have resolved.
        Map<Long, Observation> webhooks = new HashMap<>();
        Map<Long, StatusCheckResult> checkResult = new HashMap<>();
        Map<Long, Long> checkTime = new HashMap<>();
        PaymentWorld[] holder = new PaymentWorld[1];
        holder[0] = world(scenario, SEED, o -> {
            if (o.source() == Observation.Source.WEBHOOK) {
                webhooks.put(o.attemptId(), o);
            } else if (o.outcome() instanceof Outcome.Pending) {
                PaymentWorld w = holder[0];
                w.simulation().scheduleAfter(3 * 3_600_000L, () -> {
                    checkTime.put(o.attemptId(), w.simulation().now());
                    checkResult.put(o.attemptId(), w.statusApi().check(o.attemptId()));
                });
            }
        });
        holder[0].run();

        assertThat(checkResult).isNotEmpty();
        long lostButResolved = 0;
        for (Map.Entry<Long, StatusCheckResult> e : checkResult.entrySet()) {
            StatusCheckResult result = e.getValue();
            assertThat(result).isNotEqualTo(StatusCheckResult.UNAVAILABLE);
            Observation webhook = webhooks.get(e.getKey());
            if (result instanceof StatusCheckResult.Resolved resolved) {
                if (webhook != null) {
                    assertThat(resolved.outcome()).as("check and webhook agree").isEqualTo(webhook.outcome());
                } else {
                    lostButResolved++;
                }
            } else if (webhook != null) {
                assertThat(webhook.timeMillis()).as("no webhook before resolution")
                        .isGreaterThan(checkTime.get(e.getKey()));
            }
        }
        assertThat(lostButResolved).as("lost webhooks still resolvable by status check").isPositive();
        long resolved = checkResult.values().stream().filter(r -> r instanceof StatusCheckResult.Resolved).count();
        assertThat(resolved / (double) checkResult.size()).isGreaterThan(0.9);
    }

    @Test
    void floodingABanksStatusApiDegradesThatBankOnly() {
        // Once bank-a has a pending attempt, every bank-a response triggers a burst of checks over
        // capacity on it, so bank-a stays overloaded for the rest of the day.
        int bankA = 0;
        int burst = scenario.banks().get(bankA).statusApiCapacityPerSecond() + 1;
        long[] target = {-1};
        PaymentWorld[] holder = new PaymentWorld[1];
        holder[0] = world(scenario, SEED, o -> {
            if (o.source() != Observation.Source.RESPONSE || !o.bank().equals("bank-a")) {
                return;
            }
            if (target[0] < 0 && o.outcome() instanceof Outcome.Pending) {
                target[0] = o.attemptId();
            }
            if (target[0] >= 0) {
                for (int i = 0; i < burst; i++) {
                    holder[0].statusApi().check(target[0]);
                }
            }
        });
        holder[0].run();
        PaymentWorld quiet = world(scenario, SEED, o -> {});
        quiet.run();

        CalibrationStats flooded = holder[0].stats();
        CalibrationStats calm = quiet.stats();
        assertThat(holder[0].statusApi().refused(bankA)).isPositive();
        assertThat(rate(flooded, bankA, CalibrationStats.Kind.TECHNICAL_DECLINE))
                .isGreaterThan(2 * rate(calm, bankA, CalibrationStats.Kind.TECHNICAL_DECLINE));
        assertThat(rate(flooded, bankA, CalibrationStats.Kind.TIMEOUT))
                .isGreaterThan(5 * rate(calm, bankA, CalibrationStats.Kind.TIMEOUT));
        int bankB = 1;
        assertThat(rate(flooded, bankB, CalibrationStats.Kind.TIMEOUT))
                .isCloseTo(rate(calm, bankB, CalibrationStats.Kind.TIMEOUT), within(0.002));
    }

    @Test
    void routerMustChooseAKnownPsp() {
        var world = new PaymentWorld(scenario, SEED, (ids, rngs) -> (context, now) ->
                new Decision("bad", List.of(new Decision.Candidate("psp-x", 1)), "psp-x", 1, ""),
                ObservationListener.NONE);

        assertThatThrownBy(world::run).isInstanceOf(IllegalStateException.class).hasMessageContaining("psp-x");
    }

    @Test
    void routerSeesTheIntentsContext() {
        List<String> banks = new ArrayList<>();
        var world = new PaymentWorld(scenario.withIntents(2_000), SEED, (ids, rngs) -> (context, now) -> {
            banks.add(context.bank());
            assertThat(context.amountPaise()).isPositive();
            assertThat(context.amountBand()).isBetween(0, scenario.amountBands().size() - 1);
            return new Decision("first", List.of(new Decision.Candidate(ids.getFirst(), 1)), ids.getFirst(), 1, "");
        }, ObservationListener.NONE);
        world.run();

        assertThat(banks).hasSize((int) world.intents());
        assertThat(banks).containsAll(world.bankIds());
    }

    @Test
    void aWorldRunsOnce() {
        PaymentWorld world = world(scenario.withIntents(100), SEED, o -> {});
        world.run();

        assertThatThrownBy(world::run).isInstanceOf(IllegalStateException.class);
    }

    private static double rate(CalibrationStats stats, int bank, CalibrationStats.Kind kind) {
        return stats.bank(bank, kind) / (double) stats.bankTotal(bank);
    }
}
