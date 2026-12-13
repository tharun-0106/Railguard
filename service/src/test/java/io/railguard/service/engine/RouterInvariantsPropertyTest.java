package io.railguard.service.engine;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.Decision;
import io.railguard.core.status.PeakHours;
import io.railguard.core.status.StatusCheckLimits;
import io.railguard.core.status.StatusCheckLimits.BankBudget;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.service.config.RailguardProperties;
import io.railguard.service.store.Rows;
import io.railguard.service.support.EngineHarness;
import io.railguard.service.support.TestProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.statistics.Statistics;

/**
 * DESIGN §5 invariants in live mode: random sequences of API calls (new intents, PSP responses,
 * cascades, attempts the cascade rules must refuse, webhooks, duplicates), clock jumps across the peak
 * window, status-API answers and restarts, then every invariant checked on the persisted rows:
 * R1 no business-decline retry, R2 no cascade from an indeterminate attempt, R3 at most one success per
 * intent, R4 NPCI limits, R5 per-bank token buckets, R7 valid decisions.
 */
class RouterInvariantsPropertyTest {

    /** 09:55 IST: the run crosses into the 10:00 peak window. */
    static final long START = Instant.parse("2025-09-01T04:25:00Z").toEpochMilli();
    static final List<String> BANKS = List.of("bank-a", "bank-g", "bank-tiny");

    @Property(tries = 60)
    void routerKeepsEveryInvariant(@ForAll long seed) {
        RailguardProperties props = TestProperties.withBanks(
                TestProperties.withResolver(TestProperties.defaults(), "voi", 1.0),
                List.of(new RailguardProperties.Bank("bank-a", 100), new RailguardProperties.Bank("bank-g", 25),
                        new RailguardProperties.Bank("bank-tiny", 2)));
        EngineHarness h = new EngineHarness(props);
        h.clock.set(START);
        SplittableRandom rng = new SplittableRandom(seed);
        h.psp.otherwise(key -> switch (rng.nextInt(4)) {
            case 0 -> new StatusCheckResult.Resolved(Outcome.SUCCESS);
            case 1 -> StatusCheckResult.UNAVAILABLE;
            default -> StatusCheckResult.STILL_PENDING;
        });
        List<Long> intents = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        Map<String, PaymentMethod> methods = new HashMap<>();
        long nextIntent = 1;
        int restarts = 0;
        for (int step = 0; step < 250; step++) {
            int op = rng.nextInt(100);
            try {
                if (op < 25) {
                    PaymentMethod m = PaymentMethod.values()[rng.nextInt(4)];
                    RouterEngine.RouteResult r = h.engine.route(new RouterEngine.RouteCommand(nextIntent, m,
                            1 + rng.nextLong(1_000_000), BANKS.get(rng.nextInt(BANKS.size()))));
                    intents.add(nextIntent++);
                    keys.add(r.attemptKey());
                    methods.put(r.attemptKey(), m);
                } else if (op < 55 && !keys.isEmpty()) {
                    // often the newest attempt, so technical declines arrive within the cascade budget
                    String key = rng.nextBoolean() ? keys.getLast() : keys.get(rng.nextInt(keys.size()));
                    respondRandomly(h, rng, key, methods.get(key));
                } else if (op < 65 && !intents.isEmpty()) {
                    // a new attempt for a cascading intent, or for any known one: the cascade guard must refuse
                    // all but cascades
                    List<Long> cascading = h.store.allIntents().stream().filter(i -> i.state().equals("CASCADING"))
                            .map(Rows.Intent::intentId).toList();
                    long id = rng.nextBoolean() && !cascading.isEmpty() ? cascading.get(rng.nextInt(cascading.size()))
                            : intents.get(rng.nextInt(intents.size()));
                    Rows.Intent i = h.store.intent(id).orElseThrow();
                    RouterEngine.RouteResult r = h.engine.route(new RouterEngine.RouteCommand(id, i.method(),
                            i.amountPaise(), i.bank()));
                    keys.add(r.attemptKey());
                    methods.put(r.attemptKey(), i.method());
                } else if (op < 75 && !keys.isEmpty()) {
                    String key = keys.get(rng.nextInt(keys.size()));
                    Rows.Attempt a = h.store.attemptByKey(key).orElseThrow();
                    boolean success = rng.nextBoolean();
                    h.webhook(a.psp(), "evt-" + rng.nextInt(40), key,
                            success ? Outcomes.Kind.SUCCESS : Outcomes.Kind.TECHNICAL_DECLINE,
                            success ? null : "PSP_5XX");
                } else if (op < 90) {
                    h.advance(rng.nextLong(120_000));
                } else if (op < 97) {
                    h.answers.runAll();
                } else {
                    h.restart();
                    restarts++;
                }
            } catch (ConflictException | InvalidRequestException | NotFoundException expected) {
                // refusals are part of the contract; anything else fails the property
            }
        }
        h.advance(3 * 3_600_000L);
        h.answers.runAll();

        checkInvariants(h, props);

        // the property is only as good as what it exercises
        PeakHours peak = peakHours();
        coverage("status checks sent", h.store.allChecks().size() > 0, 80);
        coverage("checks in peak hours", h.store.allChecks().stream().anyMatch(c -> peak.isPeak(c.sentAt())), 50);
        coverage("cascades", h.store.allAttempts().stream().anyMatch(a -> a.attemptNumber() > 1), 80);
        coverage("restarts", restarts > 0, 50);
        coverage("resolved by status check", h.store.allAttempts().stream()
                .anyMatch(a -> a.finalSource() == io.railguard.core.routing.ObservedOutcome.Source.STATUS_CHECK), 50);
    }

    private static void coverage(String label, boolean happened, double minPercent) {
        Statistics.label(label).collect(happened);
        Statistics.label(label).coverage(c -> c.check(true).percentage(p -> p >= minPercent));
    }

    private static PeakHours peakHours() {
        return new PeakHours(19_800, List.of(new PeakHours.Window(600, 780), new PeakHours.Window(1020, 1290)));
    }

    private static void respondRandomly(EngineHarness h, SplittableRandom rng, String key, PaymentMethod m) {
        int roll = rng.nextInt(100);
        Outcomes.Kind kind = roll < 40 ? Outcomes.Kind.SUCCESS : roll < 50 ? Outcomes.Kind.BUSINESS_DECLINE
                : roll < 70 ? Outcomes.Kind.TECHNICAL_DECLINE : roll < 90 ? Outcomes.Kind.PENDING
                : Outcomes.Kind.TIMEOUT;
        String code = switch (kind) {
            case BUSINESS_DECLINE -> switch (m) {
                case UPI_COLLECT, UPI_INTENT -> "ZM";
                case CARD -> "CARD_05";
                case NETBANKING -> "NB_CANCELLED";
            };
            case TECHNICAL_DECLINE -> "PSP_5XX";
            default -> null;
        };
        h.engine.respond(new RouterEngine.ResponseCommand(key, kind, code, rng.nextLong(5_000)));
    }

    private static void checkInvariants(EngineHarness h, RailguardProperties props) {
        Map<Long, List<Rows.Attempt>> byIntent = h.store.allAttempts().stream()
                .collect(Collectors.groupingBy(Rows.Attempt::intentId, TreeMap::new, Collectors.toList()));
        Map<Long, Rows.Attempt> attempts = new HashMap<>();
        for (List<Rows.Attempt> list : byIntent.values()) {
            list.sort(Comparator.comparingInt(Rows.Attempt::attemptNumber));
            for (int n = 0; n < list.size(); n++) {
                Rows.Attempt a = list.get(n);
                attempts.put(a.attemptId(), a);
                assertThat(a.attemptNumber()).isEqualTo(n + 1);
                if (n + 1 < list.size()) {
                    // R1, R2: only a technical response, never a business decline or an indeterminate one, cascades
                    assertThat(a.response()).as("attempt before a cascade").isNotNull();
                    assertThat(a.response().kind()).as("R1/R2 for %s", a.attemptKey()).isEqualTo("TECHNICAL_DECLINE");
                    // DESIGN §8.6: the technical decline arrived within the user's time budget
                    assertThat(a.respondedAt() - list.getFirst().createdAt())
                            .isLessThanOrEqualTo(props.cascade().userBudget().toMillis());
                }
            }
            assertThat(list.size()).isLessThanOrEqualTo(props.cascade().maxAttempts());
            long successes = list.stream().filter(a -> isSuccess(a.response()) || isSuccess(a.finalOutcome())).count();
            assertThat(successes).as("R3 for intent %d", list.getFirst().intentId()).isLessThanOrEqualTo(1);
        }
        // R7
        for (Rows.DecisionRow d : h.store.allDecisions()) {
            Decision decision = d.decision();
            assertThat(decision.propensity()).isGreaterThan(0).isLessThanOrEqualTo(1);
            assertThat(decision.chosenIsCandidate()).isTrue();
            assertThat(decision.candidates()).allSatisfy(c -> assertThat(c.score()).isFinite());
            assertThat(decision.chosenPsp()).isEqualTo(attempts.get(d.attemptId()).psp());
        }
        // R4, R5
        StatusCheckLimits limits = new StatusCheckLimits(props.limits().minDelay().toMillis(),
                props.limits().maxChecksPerAttempt(), props.limits().window().toMillis(),
                props.limits().tokenRateFraction(), props.limits().burstSeconds(),
                props.limits().peakNonCustomerFraction());
        PeakHours peak = peakHours();
        Map<Long, List<Long>> perAttempt = new TreeMap<>();
        Map<String, List<Long>> perBank = new TreeMap<>();
        for (Rows.StatusCheck c : h.store.allChecks()) {
            Rows.Attempt a = attempts.get(c.attemptId());
            assertThat(a.response()).isNotNull();
            assertThat(a.response().kind()).isIn("PENDING", "TIMEOUT");
            assertThat(c.sentAt()).as("R4 minimum delay").isGreaterThanOrEqualTo(a.createdAt() + limits.minDelayMs());
            assertThat(c.sentAt()).isGreaterThanOrEqualTo(a.respondedAt());
            if (a.finalAt() != null) {
                assertThat(c.sentAt()).as("no check after resolution").isLessThanOrEqualTo(a.finalAt());
            }
            perAttempt.computeIfAbsent(c.attemptId(), k -> new ArrayList<>()).add(c.sentAt());
            perBank.computeIfAbsent(c.bank(), k -> new ArrayList<>()).add(c.sentAt());
        }
        for (List<Long> times : perAttempt.values()) {
            for (int i = limits.maxChecksPerAttempt(); i < times.size(); i++) {
                assertThat(times.get(i) - times.get(i - limits.maxChecksPerAttempt())).as("R4 per-attempt cap")
                        .isGreaterThanOrEqualTo(limits.windowMs());
            }
        }
        for (Map.Entry<String, List<Long>> e : perBank.entrySet()) {
            int capacity = props.banks().stream().filter(b -> b.id().equals(e.getKey())).findFirst().orElseThrow()
                    .statusApiCapacityPerSecond();
            BankBudget budget = limits.budgetFor(capacity);
            List<Long> times = e.getValue().stream().sorted().toList();
            double burst = budget.capacityMicros() / (double) BankBudget.MICROS_PER_TOKEN;
            for (int i = 0; i < times.size(); i++) {
                for (int j = i; j < times.size(); j++) {
                    double allowed = burst + budget.tokensPerSecond() * (times.get(j) - times.get(i)) / 1000.0;
                    assertThat((double) (j - i + 1)).as("R5 token bucket of %s", e.getKey())
                            .isLessThanOrEqualTo(allowed + 1e-9);
                }
            }
            Map<Long, Long> peakPerSecond = times.stream().filter(peak::isPeak)
                    .collect(Collectors.groupingBy(t -> Math.floorDiv(t, 1000L), Collectors.counting()));
            assertThat(peakPerSecond.values()).as("R4 peak cap of %s", e.getKey())
                    .allSatisfy(n -> assertThat(n).isLessThanOrEqualTo(budget.peakNonCustomerPerSecond()));
        }
    }

    private static boolean isSuccess(Rows.StoredOutcome o) {
        return o != null && o.kind().equals("SUCCESS");
    }
}
