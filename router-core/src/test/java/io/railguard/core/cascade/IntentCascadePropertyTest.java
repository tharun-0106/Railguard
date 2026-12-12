package io.railguard.core.cascade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.cascade.IntentCascade.Cascade;
import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;

/**
 * Cascade safety (DESIGN §5 R1–R3, §8.6) against random response sequences. A small world drives
 * one intent: each attempt draws a response (success, business or technical decline, pending,
 * timeout) and, if indeterminate, a hidden true outcome that is revealed later. The world is
 * adversarial: at every step it also tries to start another attempt, and the machine must refuse
 * unless the previous attempt was a technical decline it allowed to cascade. Assertions are stated
 * independently of the machine's own bookkeeping. Sequences come from a jqwik-chosen seed.
 */
class IntentCascadePropertyTest {

    static final List<String> PSPS = List.of("psp-a", "psp-b", "psp-c", "psp-d");
    static final Outcome TECH = new Outcome.TechnicalDecline(DeclineCodes.UPI_DEBIT_FAILED);
    static final Outcome BUSINESS = new Outcome.BusinessDecline(DeclineCodes.UPI_RISK);

    /** One attempt as the world saw it. */
    record Step(String psp, Outcome response, Outcome trueOutcome, long respondedAt, AttemptKey key) {}

    /** Drives one intent to its end and returns its attempts. */
    static List<Step> drive(long seed, CascadeRules rules) {
        SplittableRandom rng = new SplittableRandom(seed);
        long intent = 1 + rng.nextLong(1_000_000);
        IntentCascade c = new IntentCascade(intent, PSPS, rules);
        List<Step> steps = new ArrayList<>();
        long now = 0;
        Set<String> eligible = c.eligible();
        while (true) {
            List<String> options = new ArrayList<>(eligible);
            String psp = options.get(rng.nextInt(options.size()));
            AttemptKey key = c.begin(psp, now);
            // the world refuses nothing: try to start a second attempt while this one is in flight
            assertThatThrownBy(() -> c.begin(psp, 0)).isInstanceOf(RuntimeException.class);

            Outcome response = switch (rng.nextInt(5)) {
                case 0 -> Outcome.SUCCESS;
                case 1 -> BUSINESS;
                case 2 -> TECH;
                case 3 -> Outcome.PENDING;
                default -> Outcome.TIMEOUT;
            };
            now += 1 + rng.nextLong(rng.nextBoolean() ? 5_000 : 90_000);
            Outcome truth = response.isFinal() ? response : rng.nextBoolean() ? Outcome.SUCCESS : TECH;
            steps.add(new Step(psp, response, truth, now, key));
            IntentCascade.Next next = c.onResponse(response, now);
            if (!response.isFinal()) {
                assertThat(next).isInstanceOf(IntentCascade.AwaitResolution.class);
                assertThatThrownBy(() -> c.begin(PSPS.getFirst(), 0)).isInstanceOf(RuntimeException.class);
                // the resolver learns the truth later; that never opens a cascade either
                assertThat(c.onResolved(truth)).isInstanceOf(IntentCascade.Stop.class);
                for (String p : PSPS) {
                    assertThatThrownBy(() -> c.begin(p, 0)).isInstanceOf(RuntimeException.class);
                }
                return steps;
            }
            if (!(next instanceof Cascade cascade)) {
                for (String p : PSPS) {
                    assertThatThrownBy(() -> c.begin(p, 0)).isInstanceOf(RuntimeException.class);
                }
                return steps;
            }
            eligible = cascade.untried();
            assertThat(cascade.next()).isEqualTo(new AttemptKey(intent, steps.size() + 1));
        }
    }

    @Property(tries = 2_000)
    void businessDeclinesNeverCascade(@ForAll long seed) {
        List<Step> steps = drive(seed, CascadeRules.defaults());
        for (int i = 0; i < steps.size() - 1; i++) {
            assertThat(steps.get(i).response()).isNotInstanceOf(Outcome.BusinessDecline.class);
        }
    }

    @Property(tries = 2_000)
    void indeterminateAttemptsNeverCascade(@ForAll long seed) {
        List<Step> steps = drive(seed, CascadeRules.defaults());
        for (int i = 0; i < steps.size() - 1; i++) {
            assertThat(steps.get(i).response().isFinal()).isTrue();
        }
    }

    @Property(tries = 2_000)
    void onlyTechnicalDeclinesCascade(@ForAll long seed, @ForAll @IntRange(min = 1, max = 5) int maxAttempts) {
        List<Step> steps = drive(seed, new CascadeRules(maxAttempts, 60_000));
        for (int i = 0; i < steps.size() - 1; i++) {
            assertThat(steps.get(i).response()).isInstanceOf(Outcome.TechnicalDecline.class);
            assertThat(steps.get(i).respondedAt()).isLessThanOrEqualTo(60_000);
        }
    }

    @Property(tries = 2_000)
    void atMostOneSuccessfulChargePerIntent(@ForAll long seed, @ForAll @IntRange(min = 1, max = 5) int maxAttempts) {
        List<Step> steps = drive(seed, new CascadeRules(maxAttempts, 600_000));
        long charges = steps.stream().filter(s -> s.trueOutcome() instanceof Outcome.Success).count();
        assertThat(charges).isLessThanOrEqualTo(1);
    }

    @Property(tries = 2_000)
    void attemptsRespectTheCapUseDistinctPspsAndKeys(@ForAll long seed,
            @ForAll @IntRange(min = 1, max = 5) int maxAttempts) {
        List<Step> steps = drive(seed, new CascadeRules(maxAttempts, 600_000));
        assertThat(steps).hasSizeLessThanOrEqualTo(Math.min(maxAttempts, PSPS.size()));
        assertThat(new HashSet<>(steps.stream().map(Step::psp).toList())).hasSize(steps.size());
        for (int i = 0; i < steps.size(); i++) {
            assertThat(steps.get(i).key().attemptNumber()).isEqualTo(i + 1);
            assertThat(steps.get(i).key().intentId()).isEqualTo(steps.getFirst().key().intentId());
        }
        assertThat(new HashSet<>(steps.stream().map(s -> s.key().value()).toList())).hasSize(steps.size());
    }
}
