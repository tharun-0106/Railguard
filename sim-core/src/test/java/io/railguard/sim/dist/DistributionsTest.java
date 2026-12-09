package io.railguard.sim.dist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DistributionsTest {

    private static final int N = 200_000;
    private final SplittableRandom rng = new SplittableRandom(7);

    @ParameterizedTest(name = "LogNormal(median={0}, sigma={1})")
    @CsvSource({"1000, 0.5", "90000, 0.9", "30000, 1.2"})
    void logNormalHasTheConfiguredMedianAndSpread(double median, double sigma) {
        var dist = new LogNormal(median, sigma);
        double[] logs = new double[N];
        for (int i = 0; i < N; i++) {
            logs[i] = Math.log(dist.sample(rng));
        }
        Arrays.sort(logs);
        double mean = Arrays.stream(logs).average().orElseThrow();
        double sd = Math.sqrt(Arrays.stream(logs).map(x -> (x - mean) * (x - mean)).sum() / N);

        assertThat(Math.exp(logs[N / 2])).isCloseTo(median, within(median * 0.02));
        assertThat(sd).isCloseTo(sigma, within(0.01));
    }

    @Test
    void logNormalSampleLongRespectsTheMinimum() {
        var dist = new LogNormal(1, 3);
        for (int i = 0; i < 10_000; i++) {
            assertThat(dist.sampleLong(rng, 5)).isGreaterThanOrEqualTo(5);
        }
    }

    @Test
    void categoricalMatchesWeights() {
        var dist = new Categorical(0.5, 0.0, 0.3, 0.2);
        int[] counts = new int[4];
        for (int i = 0; i < N; i++) {
            counts[dist.sample(rng)]++;
        }

        assertThat(counts[0] / (double) N).isCloseTo(0.5, within(0.005));
        assertThat(counts[1]).isZero();
        assertThat(counts[2] / (double) N).isCloseTo(0.3, within(0.005));
        assertThat(counts[3] / (double) N).isCloseTo(0.2, within(0.005));
    }

    @Test
    void mixtureDrawsFromEachComponentByWeight() {
        // Components far apart, so each sample's component is obvious from its size.
        var mixture = new LogNormalMixture(new double[] {0.8, 0.2},
                List.of(new LogNormal(10, 0.1), new LogNormal(10_000, 0.1)));
        int large = 0;
        for (int i = 0; i < N; i++) {
            if (mixture.sample(rng) > 1_000) {
                large++;
            }
        }

        assertThat(large / (double) N).isCloseTo(0.2, within(0.005));
    }

    @Test
    void invalidParametersAreRejected() {
        assertThatThrownBy(() -> new LogNormal(0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LogNormal(1, -0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LogNormal(Double.NaN, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(Categorical::new).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Categorical(0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Categorical(0.5, -0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LogNormalMixture(new double[] {1}, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
