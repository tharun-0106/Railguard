package io.railguard.core.health;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.ObservedOutcome;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.DoubleRange;
import net.jqwik.api.constraints.IntRange;

/**
 * For any observation stream and configuration: transitions are well-formed (each starts from the
 * key's current state; HEALTHY goes up, DOWN only recovers, never DOWN → DEGRADED); recovery never
 * comes sooner than the cool-down after the key's previous change; and the same stream gives the
 * same transitions. Streams come from a jqwik-chosen seed so failures shrink and replay.
 */
class CusumDetectorPropertyTest {

    static final List<String> PSPS = List.of("psp-a", "psp-b", "psp-c");
    static final List<String> BANKS = List.of("bank-a", "bank-b", "bank-c");

    static List<HealthTransition> play(long seed, CusumDetector.Config config) {
        List<HealthTransition> out = new ArrayList<>();
        CusumDetector d = new CusumDetector(PSPS, BANKS, config, out::add);
        SplittableRandom rng = new SplittableRandom(seed);
        long t = CusumDetectorTest.T0;
        double[] rate = {0.003, 0.003, 0.003};
        List<Long> open = new ArrayList<>();
        for (int i = 0; i < 3_000; i++) {
            t += rng.nextInt(20) == 0 ? rng.nextLong(1_800_000) : rng.nextLong(2_000);
            if (rng.nextInt(200) == 0) {
                rate[rng.nextInt(3)] = rng.nextDouble() < 0.5 ? 0.003 : rng.nextDouble();
            }
            int p = rng.nextInt(PSPS.size());
            String bank = rng.nextInt(10) == 0 ? "bank-z" : BANKS.get(rng.nextInt(BANKS.size()));
            int kind = rng.nextInt(20);
            Outcome o;
            ObservedOutcome.Source source = ObservedOutcome.Source.RESPONSE;
            long attempt = i;
            if (kind == 0) {
                o = Outcome.PENDING;
                open.add(attempt);
            } else if (kind == 1) {
                o = Outcome.TIMEOUT;
                open.add(attempt);
            } else if (kind == 2 && !open.isEmpty()) {
                attempt = open.remove(rng.nextInt(open.size()));
                source = rng.nextBoolean() ? ObservedOutcome.Source.WEBHOOK : ObservedOutcome.Source.STATUS_CHECK;
                o = rng.nextDouble() < rate[p] ? CusumDetectorTest.TECH : Outcome.SUCCESS;
            } else if (kind == 3) {
                o = CusumDetectorTest.BUSINESS;
            } else {
                o = rng.nextDouble() < rate[p] ? CusumDetectorTest.TECH : Outcome.SUCCESS;
            }
            d.observe(new ObservedOutcome(t, source, attempt, attempt, PSPS.get(p), bank, PaymentMethod.UPI_INTENT, o));
        }
        return out;
    }

    @Property(tries = 300)
    void transitionsAreWellFormedAndRespectTheCooldown(@ForAll long seed,
            @ForAll @DoubleRange(min = 0.01, max = 0.5) double shift,
            @ForAll @IntRange(min = 1, max = 30) int alarmThreshold) {
        CusumDetector.Config config = CusumDetector.Config.of(shift, alarmThreshold);
        Map<String, HealthState> state = new HashMap<>(); // lookup only
        Map<String, Long> since = new HashMap<>(); // lookup only
        long last = Long.MIN_VALUE;
        for (HealthTransition x : play(seed, config)) {
            String key = x.psp() + "/" + x.bank();
            assertThat(x.from()).isEqualTo(state.getOrDefault(key, HealthState.HEALTHY));
            assertThat(x.timeMillis()).isGreaterThanOrEqualTo(last);
            switch (x.from()) {
                case HEALTHY -> assertThat(x.to()).isIn(HealthState.DEGRADED, HealthState.DOWN);
                case DEGRADED -> assertThat(x.to()).isIn(HealthState.DOWN, HealthState.HEALTHY);
                case DOWN -> assertThat(x.to()).isEqualTo(HealthState.HEALTHY);
            }
            if (x.to() == HealthState.HEALTHY) {
                assertThat(x.timeMillis() - since.get(key)).isGreaterThanOrEqualTo(config.cooldownMillis());
            } else {
                assertThat(x.statistic()).isGreaterThanOrEqualTo(
                        x.to() == HealthState.DOWN ? config.downThreshold() : config.alarmThreshold());
            }
            state.put(key, x.to());
            since.put(key, x.timeMillis());
            last = x.timeMillis();
        }
    }

    @Property(tries = 100)
    void theSameStreamGivesTheSameTransitions(@ForAll long seed) {
        CusumDetector.Config config = CusumDetector.Config.of(0.05, 6);

        assertThat(play(seed, config)).isEqualTo(play(seed, config));
    }
}
