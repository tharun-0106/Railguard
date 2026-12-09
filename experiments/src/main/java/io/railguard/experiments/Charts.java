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
                .title(s.name() + " (" + set + "): success rate in the incident's segments, " + seeds + " seeds")
                .xAxisTitle("Local time").yAxisTitle("Success rate, %").build();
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
        st.setDatePattern("HH:mm");
        st.setTimezone(TimeZone.getTimeZone(s.startTime().getOffset()));
        st.setDecimalPattern("0.0");
        st.setSeriesColors(SERIES);
        st.setAntiAlias(true);
        st.setAnnotationLineColor(AXIS);
        st.setAnnotationLineStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f,
                new float[] {4f, 4f}, 0f));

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
