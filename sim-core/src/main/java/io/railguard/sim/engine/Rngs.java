package io.railguard.sim.engine;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.SplittableRandom;

/**
 * Seeded random streams, one per simulator component.
 *
 * <p>The seed of a stream is a fixed function of (run seed, component name): FNV-1a over the name's
 * UTF-8 bytes, mixed with the run seed through SplitMix64. Components therefore draw from independent
 * streams, and adding draws to one component never shifts another. This is the only source of
 * randomness in a simulation run.
 */
public final class Rngs {

    private final long runSeed;

    public Rngs(long runSeed) {
        this.runSeed = runSeed;
    }

    public long runSeed() {
        return runSeed;
    }

    /** A fresh stream for {@code component}; the same name always yields the same stream. */
    public SplittableRandom stream(String component) {
        return new SplittableRandom(seedFor(runSeed, component));
    }

    /** Stream seed for (run seed, component name). Stable across JVMs and platforms. */
    static long seedFor(long runSeed, String component) {
        Objects.requireNonNull(component, "component");
        long hash = 0xcbf29ce484222325L;
        for (byte b : component.getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xff;
            hash *= 0x100000001b3L;
        }
        return mix64(mix64(runSeed) ^ hash);
    }

    /** SplitMix64 finaliser. */
    static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
