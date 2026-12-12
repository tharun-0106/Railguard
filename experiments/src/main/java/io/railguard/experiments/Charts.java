package io.railguard.experiments;

import io.railguard.sim.scenario.Incident;
import io.railguard.sim.scenario.Scenario;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;
import org.knowm.xchart.AnnotationLine;
import org.knowm.xchart.AnnotationText;
import org.knowm.xchart.BitmapEncoder;
import org.knowm.xchart.XYChart;
import org.knowm.xchart.XYChartBuilder;
import org.knowm.xchart.XYSeries;
import org.knowm.xchart.style.Styler;
import org.knowm.xchart.style.lines.SeriesLines;
import org.knowm.xchart.style.markers.SeriesMarkers;

/**
 * Line chart per scenario: success rate over time for the intents in the incidents' segments
 * (methods × payer banks; every segment if there is no incident), pooled over seeds, one line per
 * policy, from two hours before the first incident to two hours after the last. Incident start and
 * end are marked with vertical lines. Colours are the validated categorical palette in fixed order.
 */
public final class Charts {

    /** Categorical slots 1–5 (blue, orange, aqua, yellow, magenta), validated for a white surface. */
    private static final Color[] SERIES = {
        new Color(0x257de0), new Color(0xf47230), new Color(0x00b894), new Color(0xf2a600), new Color(0xee7fac),
    };
    /** Lines a per-scenario chart can draw: one palette slot each. */
    static final int MAX_SERIES = SERIES.length;
    private static final Color TEXT = new Color(0x191919);
    private static final Color TEXT_SECONDARY = new Color(0x666666);
    private static final Color GRID = new Color(0xe7e7e7);
    private static final Color AXIS = new Color(0xc2c2c2);
    private static final long MARGIN_MS = 2 * 3_600_000L;

    private Charts() {}

    static String fileName(String label, String scenario) {
        return label + "-" + scenario + ".png";
    }

    /** Writes one PNG per scenario into {@code dir}. */
    static void write(Path dir, String label, String set, List<Scenario> scenarios, List<Policies.Spec> policies,
            List<RunSummary> runs) {
        System.setProperty("java.awt.headless", "true");
        try {
            Files.createDirectories(dir);
            for (Scenario s : scenarios) {
                XYChart chart = chart(s, set, policies, runs);
                BitmapEncoder.saveBitmapWithDPI(chart, dir.resolve(fileName(label, s.name())).toString(),
                        BitmapEncoder.BitmapFormat.PNG, 144);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write charts to " + dir, e);
        }
    }

    static XYChart chart(Scenario s, String set, List<Policies.Spec> policies, List<RunSummary> runs) {
        return chart(s, set, policies, runs, "success rate in the incident's segments");
    }

    /** House style: white surface, recessive grid and axes, legend below, palette in fixed order. */
    private static org.knowm.xchart.style.XYStyler style(XYChart chart) {
        var st = chart.getStyler();
        st.setChartBackgroundColor(Color.WHITE);
        st.setPlotBackgroundColor(Color.WHITE);
        st.setPlotBorderVisible(false);
        st.setPlotGridLinesColor(GRID);
        st.setPlotGridVerticalLinesVisible(false);
        st.setAxisTickLabelsColor(TEXT_SECONDARY);
        st.setAxisTickMarksColor(AXIS);
        st.setChartFontColor(TEXT);
        st.setChartTitleBoxVisible(false);
        st.setChartTitleFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
        st.setAxisTitleFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        st.setAxisTickLabelsFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        st.setLegendFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        st.setLegendPosition(Styler.LegendPosition.OutsideS);
        st.setLegendLayout(Styler.LegendLayout.Horizontal);
        st.setLegendBorderColor(Color.WHITE);
        st.setDecimalPattern("0.0");
        st.setSeriesColors(SERIES);
        st.setAntiAlias(true);
        st.setAnnotationLineColor(AXIS);
        st.setAnnotationLineStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f,
                new float[] {4f, 4f}, 0f));
        return st;
    }

    /** Headline chart file for a scenario, e.g. {@code headline-holdout-pending_surge.png}. */
    static String headlineFileName(String set, String scenario) {
        return fileName("headline-" + set, scenario);
    }

    /**
     * The headline charts (DESIGN §13): success rate over time, {@code baseline} against {@code proposed},
     * on each of {@code scenarios} present in the runs.
     */
    static void headline(Path dir, String set, List<Scenario> scenarios, List<String> names, Policies.Spec baseline,
            Policies.Spec proposed, List<RunSummary> runs) {
        System.setProperty("java.awt.headless", "true");
        try {
            Files.createDirectories(dir);
            for (Scenario s : scenarios) {
                if (names.contains(s.name())) {
                    XYChart chart = chart(s, set, List.of(baseline, proposed), runs,
                            "success rate in the incident's segments, equal check budget");
                    BitmapEncoder.saveBitmapWithDPI(chart, dir.resolve(headlineFileName(set, s.name())).toString(),
                            BitmapEncoder.BitmapFormat.PNG, 144);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write charts to " + dir, e);
        }
    }

    /** One line of the budget curve: means and 95% CI bounds per budget percent. */
    record CurveSeries(String name, double[] percents, double[] mean, double[] low, double[] high) {}

    /**
     * Incident-window success against status-check budget, one line per budgeted policy (error bars:
     * the larger side of each 95% CI), and the reference policy's value as a dashed horizontal line.
     * Colours follow the policy: the reference keeps palette slot 1 as in every other chart.
     */
    static void budgetCurve(Path file, String title, String referenceName, double reference,
            List<CurveSeries> series) {
        System.setProperty("java.awt.headless", "true");
        XYChart chart = new XYChartBuilder().width(1000).height(520).title(title)
                .xAxisTitle("Status-check budget, % of the reference's spend on the same seed")
                .yAxisTitle("Incident-window success, %").build();
        var st = style(chart);
        st.setXAxisDecimalPattern("0");
        st.setErrorBarsColorSeriesColor(true);
        double lo = series.stream().flatMapToDouble(c -> java.util.Arrays.stream(c.percents())).min().orElse(50);
        double hi = series.stream().flatMapToDouble(c -> java.util.Arrays.stream(c.percents())).max().orElse(125);
        XYSeries ref = chart.addSeries(referenceName + " (reference, 100%)", new double[] {lo, hi},
                new double[] {reference, reference});
        ref.setMarker(SeriesMarkers.NONE);
        ref.setLineStyle(SeriesLines.DASH_DASH);
        ref.setLineWidth(2f);
        ref.setLineColor(SERIES[0]);
        for (int i = 0; i < series.size() && i + 1 < SERIES.length; i++) {
            CurveSeries c = series.get(i);
            double[] err = new double[c.mean().length];
            for (int j = 0; j < err.length; j++) {
                err[j] = Math.max(c.mean()[j] - c.low()[j], c.high()[j] - c.mean()[j]);
            }
            XYSeries line = chart.addSeries(c.name(), c.percents(), c.mean(), err);
            line.setMarker(SeriesMarkers.CIRCLE);
            line.setMarkerColor(SERIES[i + 1]);
            line.setLineStyle(SeriesLines.SOLID);
            line.setLineWidth(2f);
            line.setLineColor(SERIES[i + 1]);
        }
        st.setMarkerSize(8);
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            BitmapEncoder.saveBitmapWithDPI(chart, file.toString(), BitmapEncoder.BitmapFormat.PNG, 144);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    /** One line of a bias-by-cutoff chart: bias per cutoff with its 95% CI. */
    record BiasSeries(String name, double[] bias, double[] low, double[] high, boolean dashed) {}

    /**
     * Off-policy estimation bias (y, percentage points, with 95% CI error bars) against the log cutoff
     * delay (x, minutes, log scale), one line per estimator; a dashed grey line marks zero bias.
     */
    static void biasByCutoff(Path file, String title, double[] cutoffMinutes, List<BiasSeries> series) {
        System.setProperty("java.awt.headless", "true");
        XYChart chart = new XYChartBuilder().width(1000).height(520).title(title)
                .xAxisTitle("Log cutoff after the window ends: 1, 10 and 60 min (log scale)")
                .yAxisTitle("Bias, estimate − online truth (pts)").build();
        var st = style(chart);
        st.setXAxisLogarithmic(true);
        st.setXAxisDecimalPattern("0");
        st.setDecimalPattern("0.0");
        st.setErrorBarsColorSeriesColor(true);
        st.setMarkerSize(8);
        XYSeries zero = chart.addSeries("zero bias", new double[] {cutoffMinutes[0], cutoffMinutes[cutoffMinutes.length - 1]},
                new double[] {0, 0});
        zero.setMarker(SeriesMarkers.NONE);
        zero.setLineStyle(SeriesLines.DASH_DASH);
        zero.setLineWidth(1.5f);
        zero.setLineColor(AXIS);
        zero.setShowInLegend(false);
        for (int i = 0; i < series.size() && i < SERIES.length; i++) {
            BiasSeries b = series.get(i);
            double[] err = new double[b.bias().length];
            for (int j = 0; j < err.length; j++) {
                err[j] = Math.max(b.bias()[j] - b.low()[j], b.high()[j] - b.bias()[j]);
                if (Double.isNaN(err[j])) {
                    err[j] = 0;
                }
            }
            XYSeries line = chart.addSeries(b.name(), cutoffMinutes, b.bias(), err);
            line.setMarker(SeriesMarkers.CIRCLE);
            line.setMarkerColor(SERIES[i]);
            line.setLineStyle(b.dashed() ? SeriesLines.DASH_DOT : SeriesLines.SOLID);
            line.setLineWidth(2f);
            line.setLineColor(SERIES[i]);
        }
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            BitmapEncoder.saveBitmapWithDPI(chart, file.toString(), BitmapEncoder.BitmapFormat.PNG, 144);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    /** One line of a trade-off chart: a point per κ, with the larger side of the 95% CI on y and a label. */
    record TradeoffSeries(String name, double[] x, double[] y, double[] yError, String[] labels) {}

    /**
     * Success (y) against a cost (x), one line per policy family through its κ values, each point labelled
     * with its κ. Colours follow the series order in the fixed palette.
     */
    static void tradeoff(Path file, String title, String xTitle, List<TradeoffSeries> series) {
        System.setProperty("java.awt.headless", "true");
        XYChart chart = new XYChartBuilder().width(1000).height(560).title(title).xAxisTitle(xTitle)
                .yAxisTitle("Success, %").build();
        var st = style(chart);
        st.setDecimalPattern("0.00");
        st.setXAxisDecimalPattern("0.0");
        st.setErrorBarsColorSeriesColor(true);
        st.setMarkerSize(8);
        st.setAnnotationTextFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        st.setAnnotationTextFontColor(TEXT_SECONDARY);
        for (int i = 0; i < series.size() && i < SERIES.length; i++) {
            TradeoffSeries c = series.get(i);
            XYSeries line = chart.addSeries(c.name(), c.x(), c.y(), c.yError());
            line.setMarker(SeriesMarkers.CIRCLE);
            line.setMarkerColor(SERIES[i]);
            line.setLineStyle(SeriesLines.SOLID);
            line.setLineWidth(2f);
            line.setLineColor(SERIES[i]);
            for (int j = 0; j < c.x().length; j++) {
                chart.addAnnotation(new AnnotationText(c.labels()[j], c.x()[j], c.y()[j], false));
            }
        }
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            BitmapEncoder.saveBitmapWithDPI(chart, file.toString(), BitmapEncoder.BitmapFormat.PNG, 144);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    private static XYChart chart(Scenario s, String set, List<Policies.Spec> policies, List<RunSummary> runs,
            String what) {
        long start = s.startMillis();
        long from = start;
        long to = s.endMillis();
        if (!s.incidents().isEmpty()) {
            from = Math.max(start, s.incidents().stream().mapToLong(Incident::startMillis).min().orElseThrow() - MARGIN_MS);
            to = Math.min(s.endMillis(),
                    s.incidents().stream().mapToLong(Incident::endMillis).max().orElseThrow() + MARGIN_MS);
        }
        int seeds = (int) runs.stream().filter(r -> r.scenario().equals(s.name())).mapToLong(RunSummary::seed)
                .distinct().count();
        XYChart chart = new XYChartBuilder().width(1000).height(520)
                .title(s.name() + " (" + set + "): " + what + ", " + seeds + " seeds")
                .xAxisTitle("Local time").yAxisTitle("Success rate, %").build();
        var st = style(chart);
        st.setDatePattern("HH:mm");
        st.setTimezone(TimeZone.getTimeZone(s.startTime().getOffset()));

        for (int i = 0; i < policies.size() && i < SERIES.length; i++) {
            Policies.Spec p = policies.get(i);
            List<Date> x = new ArrayList<>();
            List<Double> y = new ArrayList<>();
            List<RunSummary> cell = ResultsWriter.cell(runs, s.name(), p.name());
            int buckets = cell.getFirst().bucketIntents().length;
            for (int b = 0; b < buckets; b++) {
                long t = start + b * RunSummary.BUCKET_MINUTES * 60_000L;
                if (t < from || t >= to) {
                    continue;
                }
                long n = 0;
                long ok = 0;
                for (RunSummary r : cell) {
                    n += r.bucketIntents()[b];
                    ok += r.bucketSuccesses()[b];
                }
                if (n > 0) {
                    x.add(new Date(t + RunSummary.BUCKET_MINUTES * 30_000L)); // bucket midpoint
                    y.add(100.0 * ok / n);
                }
            }
            XYSeries series = chart.addSeries(p.name() + (p.bypassesLimits() ? " (bypasses NPCI limits)" : ""), x, y);
            series.setMarker(SeriesMarkers.NONE);
            series.setLineStyle(SeriesLines.SOLID);
            series.setLineWidth(2f);
            series.setLineColor(SERIES[i]);
        }
        for (Incident incident : s.incidents()) {
            for (long t : new long[] {incident.startMillis(), incident.endMillis()}) {
                chart.addAnnotation(new AnnotationLine(t, true, false));
            }
        }
        return chart;
    }
}
