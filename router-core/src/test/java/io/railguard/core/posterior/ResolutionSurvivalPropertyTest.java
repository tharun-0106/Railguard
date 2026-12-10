package io.railguard.core.posterior;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;

/**
 * S(a) and q(a) stay well-formed for any observation stream: S(0) = 1, S non-increasing in age,
 * S, q and the failure share in [0, 1] with q + failure ≤ 1; the same stream gives identical estimates.
 * Streams are built from a jqwik-chosen seed so failures shrink and replay.
 */
class ResolutionSurvivalPropertyTest {

    static final List<String> PSPS = ResolutionSurvivalTest.PSPS;
    static final List<String> BANKS = ResolutionSurvivalTest.BANKS;
    static final List<String> QUERY_BANKS = List.of("bank-a", "bank-b", "bank-z");
    static final long[] AGES = {0, 1, 14_999, 15_000, 45_000, 89_999, 90_000, 400_000, 1_000_000, 3_600_000,
        7_000_000, 14_400_000, 86_400_000};
    static final long T0 = ResolutionSurvivalTest.T0;

    /** Applies a random stream of starts and resolutions with occasional updates; returns the final time. */
    static long play(ResolutionSurvival s, long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        List<Long> open = new ArrayList<>();
        long t = T0;
        long nextId = 0;
        int steps = 1 + rng.nextInt(400);
        for (int i = 0; i < steps; i++) {
            t += rng.nextInt(4) == 0 ? rng.nextLong(3_600_000) : rng.nextLong(5_000);
            int action = rng.nextInt(10);
            if (action < 5 || open.isEmpty()) {
                String bank = rng.nextInt(8) == 0 ? "bank-z" : BANKS.get(rng.nextInt(BANKS.size()));
                Kind kind = rng.nextInt(4) == 0 ? Kind.TIMEOUT : Kind.PENDING;
                s.start(nextId, PSPS.get(rng.nextInt(PSPS.size())), bank, kind, t);
                open.add(nextId++);
            } else if (action < 9) {
                long id = open.remove(rng.nextInt(open.size()));
                Outcome outcome = switch (rng.nextInt(3)) {
                    case 0 -> Outcome.SUCCESS;
                    case 1 -> ResolutionSurvivalTest.TECH;
                    default -> rng.nextInt(5) == 0 ? ResolutionSurvivalTest.BUSINESS : Outcome.SUCCESS;
                };
                s.resolve(id, outcome, t);
            } else {
                s.update(t);
            }
        }
        s.update(t);
        return t;
    }

    static ResolutionSurvival.Config config(long seed) {
        SplittableRandom rng = new SplittableRandom(~seed);
        return new ResolutionSurvival.Config(60_000.0 + rng.nextDouble() * 7_200_000, 0.01 + rng.nextDouble() * 50,
                0.01 + rng.nextDouble() * 0.99, rng.nextDouble(), ResolutionSurvival.DEFAULT_EDGES);
    }

    @Property(tries = 1_000)
    void estimatesAreWellFormed(@ForAll long seed) {
        ResolutionSurvival s = new ResolutionSurvival(PSPS, BANKS, config(seed));
        play(s, seed);
        for (String psp : List.of("psp-a", "psp-b", "psp-z")) {
            for (String bank : QUERY_BANKS) {
                for (Kind kind : Kind.values()) {
                    assertThat(s.survival(psp, bank, kind, 0)).isEqualTo(1.0);
                    double previous = 1.0;
                    for (long age : AGES) {
                        double survival = s.survival(psp, bank, kind, age);
                        double success = s.eventualSuccess(psp, bank, kind, age);
                        double failure = s.eventualFailure(psp, bank, kind, age);
                        assertThat(survival).isBetween(0.0, 1.0).isLessThanOrEqualTo(previous);
                        assertThat(success).isBetween(0.0, 1.0);
                        assertThat(failure).isBetween(0.0, 1.0);
                        assertThat(success + failure).isLessThanOrEqualTo(1.0 + 1e-12);
                        previous = survival;
                    }
                }
            }
        }
    }

    @Property(tries = 200)
    void sameStreamGivesIdenticalEstimates(@ForAll long seed) {
        ResolutionSurvival a = new ResolutionSurvival(PSPS, BANKS, config(seed));
        ResolutionSurvival b = new ResolutionSurvival(PSPS, BANKS, config(seed));
        play(a, seed);
        play(b, seed);
        for (String psp : PSPS) {
            for (String bank : QUERY_BANKS) {
                for (long age : AGES) {
                    assertThat(a.survival(psp, bank, Kind.PENDING, age)).isEqualTo(b.survival(psp, bank, Kind.PENDING, age));
                    assertThat(a.eventualSuccess(psp, bank, Kind.TIMEOUT, age))
                            .isEqualTo(b.eventualSuccess(psp, bank, Kind.TIMEOUT, age));
                }
            }
        }
        assertThat(a.openCount()).isEqualTo(b.openCount());
    }
}
