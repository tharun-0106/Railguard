package io.railguard.experiments.ope;

import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.ope.censoring.CensoringModel;
import io.railguard.ope.estimate.Estimators;
import io.railguard.ope.estimate.EvaluationSet;
import io.railguard.ope.estimate.OffPolicyEstimator;
import io.railguard.ope.estimate.TargetPolicy;
import io.railguard.ope.log.LogRecord;
import io.railguard.ope.log.LogSnapshot;
import io.railguard.ope.log.LoggedRow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Off-policy evaluation of one logging run (DESIGN §9): for every window and every log cutoff, cuts the
 * log at window end + cutoff and runs every estimator for every target policy. The censoring model is
 * the router's resolution life table (DESIGN §8.2 defaults) learned from the log alone, advanced through
 * the snapshots in time order. Returns numbers only, so the log can be dropped after the run.
 */
public final class OpeRun {

    /** Log cutoff delays after a window's end: 1 min, 10 min, 1 h. */
    public static final List<Long> CUTOFFS_MILLIS = List.of(60_000L, 600_000L, 3_600_000L);

    /** The longest cutoff; windows must end at least this long before the arrivals stop. */
    public static long maxCutoffMillis() {
        return CUTOFFS_MILLIS.getLast();
    }

    /**
     * Estimates of one logging run.
     *
     * @param values       [window][cutoff][target][estimator] estimate (NaN if undefined)
     * @param rows         [window] logged rows in the window
     * @param pendingShare [window][cutoff] share of the window's rows pending at the cutoff
     */
    public record LogResult(double[][][][] values, int[] rows, double[][] pendingShare) {}

    private record Snapshot(long time, int window, int cutoff) {}

    private OpeRun() {}

    /**
     * @param psps    the PSP ids the router knows
     * @param banks   the payer bank ids the router knows
     * @param log     the run's decision log
     * @param windows the scenario's evaluation windows
     * @param targets the policies to evaluate
     * @param scenarioStart the scenario's start, epoch ms (minute alignment of windows)
     */
    public static LogResult evaluate(List<String> psps, List<String> banks, List<LogRecord> log,
            List<Windows.Window> windows, List<TargetPolicy> targets, long scenarioStart) {
        List<OffPolicyEstimator> estimators = Estimators.grid();
        List<List<LogRecord>> inWindow = new ArrayList<>();
        int[] rows = new int[windows.size()];
        for (int w = 0; w < windows.size(); w++) {
            Windows.Window window = windows.get(w);
            List<LogRecord> sel = new ArrayList<>();
            for (LogRecord r : log) {
                if (window.covers(scenarioStart, r)) {
                    sel.add(r);
                }
            }
            inWindow.add(sel);
            rows[w] = sel.size();
        }
        List<Snapshot> snapshots = new ArrayList<>();
        for (int w = 0; w < windows.size(); w++) {
            for (int c = 0; c < CUTOFFS_MILLIS.size(); c++) {
                snapshots.add(new Snapshot(windows.get(w).endMillis() + CUTOFFS_MILLIS.get(c), w, c));
            }
        }
        snapshots.sort(Comparator.comparingLong(Snapshot::time).thenComparingInt(Snapshot::window)
                .thenComparingInt(Snapshot::cutoff));

        double[][][][] values = new double[windows.size()][CUTOFFS_MILLIS.size()][targets.size()][estimators.size()];
        double[][] pending = new double[windows.size()][CUTOFFS_MILLIS.size()];
        CensoringModel model = new CensoringModel(psps, banks, ResolutionSurvival.Config.defaults(), log);
        for (Snapshot s : snapshots) {
            model.advanceTo(s.time());
            List<LoggedRow> cut = LogSnapshot.cut(inWindow.get(s.window()), s.time());
            for (int t = 0; t < targets.size(); t++) {
                EvaluationSet data = EvaluationSet.of(cut, targets.get(t), model);
                pending[s.window()][s.cutoff()] = data.pendingShare();
                for (int e = 0; e < estimators.size(); e++) {
                    values[s.window()][s.cutoff()][t][e] = estimators.get(e).estimate(data);
                }
            }
        }
        return new LogResult(values, rows, pending);
    }
}
