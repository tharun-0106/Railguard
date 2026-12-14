package io.railguard.experiments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/** Bootstrap CIs, section replacement, quantiles and policy names. */
class ReportingTest {

    @Test
    void bootstrapIsDeterministicAndCoversTheMean() {
        SplittableRandom rng = new SplittableRandom(3);
        double[] x = new double[50];
        for (int i = 0; i < x.length; i++) {
            x[i] = 10 + rng.nextGaussian();
        }

        Bootstrap.Ci a = Bootstrap.meanCi(x, "label");
        Bootstrap.Ci b = Bootstrap.meanCi(x, "label");

        assertThat(a).isEqualTo(b);
        assertThat(a.low()).isLessThan(a.mean()).isLessThan(10.4);
        assertThat(a.high()).isGreaterThan(a.mean()).isGreaterThan(9.6);
        // width close to 2 × 1.96 × σ/√n
        assertThat(a.high() - a.low()).isCloseTo(2 * 1.96 / Math.sqrt(50), within(0.15));
    }

    @Test
    void bootstrapCoverageIsAboutNinetyFivePercent() {
        SplittableRandom rng = new SplittableRandom(8);
        int covered = 0;
        int trials = 400;
        for (int t = 0; t < trials; t++) {
            double[] x = new double[50];
            for (int i = 0; i < x.length; i++) {
                x[i] = rng.nextGaussian();
            }
            Bootstrap.Ci ci = Bootstrap.meanCi(x, "t" + t, 2_000);
            if (ci.low() <= 0 && 0 <= ci.high()) {
                covered++;
            }
        }
        assertThat((double) covered / trials).isBetween(0.90, 0.98);
    }

    @Test
    void bootstrapSkipsUndefinedValues() {
        Bootstrap.Ci ci = Bootstrap.meanCi(new double[] {Double.NaN, 2, 2}, "x");
        assertThat(ci.mean()).isEqualTo(2);
        assertThat(ci.n()).isEqualTo(2);
        assertThat(Bootstrap.meanCi(new double[] {Double.NaN}, "x").mean()).isNaN();
    }

    @Test
    void sectionIsReplacedInPlace() {
        String doc = "# R\n\nintro\n\n<!-- BEGIN GENERATED x -->\nold\n<!-- END GENERATED x -->\n\n## Later\n";
        String section = "<!-- BEGIN GENERATED x -->\nnew\n<!-- END GENERATED x -->\n";

        assertThat(ResultsWriter.replaceSection(doc, "x", section))
                .isEqualTo("# R\n\nintro\n\n<!-- BEGIN GENERATED x -->\nnew\n<!-- END GENERATED x -->\n\n## Later\n");
        assertThat(ResultsWriter.replaceSection("# R\n", "x", section)).isEqualTo("# R\n\n" + section);
        assertThatThrownBy(() -> ResultsWriter.replaceSection("<!-- BEGIN GENERATED x -->", "x", section))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sectionReplacementIsStableOnCrlfCheckouts() {
        String section = "<!-- BEGIN GENERATED x -->\nnew\n<!-- END GENERATED x -->\n";
        // a Windows checkout (core.autocrlf) turns every line break of the committed file into \r\n
        String atEnd = "# R\r\n\r\n<!-- BEGIN GENERATED x -->\r\nnew\r\n<!-- END GENERATED x -->\r\n";
        String inMiddle = atEnd + "\r\n## Later\r\n";

        assertThat(ResultsWriter.replaceSection(atEnd, "x", section)).isEqualTo("# R\r\n\r\n" + section);
        assertThat(ResultsWriter.replaceSection(inMiddle, "x", section))
                .isEqualTo("# R\r\n\r\n" + section + "\r\n## Later\r\n");
        String once = ResultsWriter.replaceSection(atEnd, "x", section);
        assertThat(ResultsWriter.replaceSection(once, "x", section)).isEqualTo(once);
    }

    @Test
    void quantileIsNearestRankCappedAtTheHorizon() {
        long[] sorted = {1, 2, 3, 4, Long.MAX_VALUE};

        assertThat(RunSummary.quantile(sorted, 0.5)).isEqualTo(3);
        assertThat(RunSummary.quantile(sorted, 0.9)).isEqualTo(RunSummary.TTR_HORIZON_MS);
        assertThat(RunSummary.quantile(new long[0], 0.5)).isZero();
    }

    @Test
    void policyNames() {
        assertThat(Policies.parseList("all")).extracting(Policies.Spec::name).containsExactlyElementsOf(Policies.ALL);
        assertThat(Policies.parseList("ts+naive, ts+naive,static+schedule")).extracting(Policies.Spec::name)
                .containsExactly("ts+naive", "static+schedule");
        assertThat(Policies.parse("ts+naive").bypassesLimits()).isTrue();
        assertThat(Policies.parse("ts+schedule").bypassesLimits()).isFalse();
    }
}
