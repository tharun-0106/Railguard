package io.railguard.sim.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.SplittableRandom;
import java.util.stream.LongStream;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

class RngsTest {

    /** Pinned values: a change here changes every simulation result, so it must be deliberate. */
    @Test
    void derivationIsStable() {
        SplittableRandom arrivals = new Rngs(42).stream("arrivals");
        assertThat(arrivals.nextLong()).isEqualTo(-3600759723142059279L);
        assertThat(arrivals.nextLong()).isEqualTo(-947715639815094992L);
        assertThat(new Rngs(0).stream("").nextLong()).isEqualTo(-1907322958244139312L);
    }

    @Property
    void sameSeedAndNameGiveSameStream(@ForAll long seed, @ForAll String name) {
        assertThat(draws(new Rngs(seed).stream(name))).containsExactly(draws(new Rngs(seed).stream(name)));
    }

    @Property
    void differentNamesGiveDifferentStreams(@ForAll long seed) {
        Rngs rngs = new Rngs(seed);
        assertThat(draws(rngs.stream("outcomes"))).isNotEqualTo(draws(rngs.stream("latency")));
    }

    @Property
    void differentSeedsGiveDifferentStreams(@ForAll long seed) {
        assertThat(draws(new Rngs(seed).stream("intents"))).isNotEqualTo(draws(new Rngs(seed + 1).stream("intents")));
    }

    private static long[] draws(SplittableRandom rng) {
        return LongStream.generate(rng::nextLong).limit(4).toArray();
    }
}
