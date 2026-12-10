package io.railguard.core.posterior;

import io.railguard.core.outcome.Outcome;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * How long indeterminate attempts stay unresolved, and how they end, per (PSP, payer bank, kind)
 * (DESIGN §8.2). It is estimated only from what the router has observed: an attempt's age starts at
 * its PENDING or TIMEOUT response and it is resolved when the router learns its final outcome (webhook
 * or status check). So S(a) is the probability that the router still does not know the outcome at age
 * a, and q(a) the probability that an attempt it still does not know about at age a eventually succeeds.
 *
 * <p><b>Estimator.</b> A decayed actuarial life table (Kaplan–Meier for grouped ages) over fixed age
 * bins. Per bin it keeps the weight of attempts that entered the bin and of resolutions in it, split
 * into success, technical failure and neutral (business decline: says nothing about the PSP, as in
 * Thompson sampling). Attempts still open are right-censored: they count as at risk in every bin they
 * have passed, and as half at risk in the bin they are in. Each attempt carries one weight, the decay
 * at its start time, so its at-risk and resolution contributions always match.
 *
 * <p><b>Pooling.</b> Hazards of a (PSP, bank) cell shrink toward the PSP's, which shrink toward the
 * global ones; each parent is worth {@code priorStrength} pseudo-attempts in every bin. The global
 * level shrinks toward a fixed prior. A bank the router does not know uses the PSP level.
 *
 * <p>Estimates are computed by {@link #update(long)} and reflect the state at that time. Uses
 * {@link StrictMath}; iteration is in insertion order, so results are identical on every platform.
 * Not thread-safe; calls must come in time order.
 */
public final class ResolutionSurvival {

    /** Why an attempt is indeterminate. Kept apart: timeouts end in success far less often. */
    public enum Kind {
        PENDING,
        TIMEOUT;

        /** The kind of an indeterminate outcome. */
        public static Kind of(Outcome outcome) {
            return switch (outcome) {
                case Outcome.Pending p -> PENDING;
                case Outcome.Timeout t -> TIMEOUT;
                default -> throw new IllegalArgumentException("not indeterminate: " + outcome.kind());
            };
        }
    }

    /** Default age-bin edges, ms: 0, 15 s, 30 s, 1, 1.5, 2, 3, 5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 240 min. */
    public static final long[] DEFAULT_EDGES = {
        0, 15_000, 30_000, 60_000, 90_000, 120_000, 180_000, 300_000, 600_000, 900_000, 1_200_000, 1_800_000,
        2_700_000, 3_600_000, 5_400_000, 7_200_000, 10_800_000, 14_400_000
    };

    /**
     * @param halfLifeMillis decay half-life of the life table
     * @param priorStrength  pseudo-attempts a parent level is worth in each bin of its children
     * @param priorHazard    global prior: share of attempts entering a bin that resolve in it
     * @param priorSuccess   global prior: share of resolutions that are successes (the rest fail)
     * @param binEdgesMillis lower edges of the age bins: starts at 0, strictly increasing; the last bin is open
     */
    public record Config(double halfLifeMillis, double priorStrength, double priorHazard, double priorSuccess,
            long[] binEdgesMillis) {
        public Config {
            if (!(halfLifeMillis > 0) || Double.isInfinite(halfLifeMillis)) {
                throw new IllegalArgumentException("halfLifeMillis must be positive and finite: " + halfLifeMillis);
            }
            if (!(priorStrength > 0) || Double.isInfinite(priorStrength)) {
                throw new IllegalArgumentException("priorStrength must be positive: " + priorStrength);
            }
            if (!(priorHazard > 0 && priorHazard <= 1)) {
                throw new IllegalArgumentException("priorHazard must be in (0, 1]: " + priorHazard);
            }
            if (!(priorSuccess >= 0 && priorSuccess <= 1)) {
                throw new IllegalArgumentException("priorSuccess must be in [0, 1]: " + priorSuccess);
            }
            binEdgesMillis = binEdgesMillis.clone();
            if (binEdgesMillis.length == 0 || binEdgesMillis[0] != 0) {
                throw new IllegalArgumentException("bin edges must start at 0");
            }
            for (int i = 1; i < binEdgesMillis.length; i++) {
                if (binEdgesMillis[i] <= binEdgesMillis[i - 1]) {
                    throw new IllegalArgumentException("bin edges must strictly increase: " + Arrays.toString(binEdgesMillis));
                }
            }
        }

        @Override
        public long[] binEdgesMillis() {
            return binEdgesMillis.clone();
        }

        /** Fixed before any experiment, not tuned: 60-min half-life, parents worth 20, prior hazard 0.5, q 0.5. */
        public static Config defaults() {
            return new Config(60 * 60_000.0, 20, 0.5, 0.5, DEFAULT_EDGES);
        }
    }

    /** Rebase once weights reach 2^REBASE_HALF_LIVES, far below double overflow. */
    private static final double REBASE_HALF_LIVES = 512;
    private static final int KINDS = Kind.values().length;

    private static final class Open {
        final int[] cells;
        final long start;
        double weight;
        int bin;

        Open(int[] cells, long start, double weight) {
            this.cells = cells;
            this.start = start;
            this.weight = weight;
        }
    }

    private final Config config;
    private final long[] edges;
    private final int bins;
    private final int pspCount;
    private final int bankCount;
    private final Map<String, Integer> pspIndex = new HashMap<>(); // lookup only
    private final Map<String, Integer> bankIndex = new HashMap<>(); // lookup only
    // Insertion (start) order: iteration order is deterministic.
    private final LinkedHashMap<Long, Open> open = new LinkedHashMap<>();
    // Per cell × bin, weights scaled to the reference time.
    private final double[] entered;
    private final double[] succeeded;
    private final double[] failed;
    private final double[] neutral;
    private final double[] openIn;
    // Estimates as of the last update, per cell × bin.
    private final double[] hazard;
    private final double[] hazardSuccess;
    private final double[] hazardFailure;
    private final double[] hazardNeutral;
    private final double[] survivalAtEdge;
    private final double[] eventualSuccess;
    private final double[] eventualFailure;
    private long reference = Long.MIN_VALUE;
    private long lastTime = Long.MIN_VALUE;

    public ResolutionSurvival(List<String> psps, List<String> banks, Config config) {
        Objects.requireNonNull(psps, "psps");
        Objects.requireNonNull(banks, "banks");
        if (new HashSet<>(psps).size() != psps.size() || new HashSet<>(banks).size() != banks.size()) {
            throw new IllegalArgumentException("psps and banks must not repeat");
        }
        for (int i = 0; i < psps.size(); i++) {
            pspIndex.put(psps.get(i), i);
        }
        for (int i = 0; i < banks.size(); i++) {
            bankIndex.put(banks.get(i), i);
        }
        this.config = Objects.requireNonNull(config, "config");
        this.edges = config.binEdgesMillis();
        this.bins = edges.length;
        this.pspCount = psps.size();
        this.bankCount = banks.size();
        int size = KINDS * (1 + pspCount + pspCount * bankCount) * bins;
        entered = new double[size];
        succeeded = new double[size];
        failed = new double[size];
        neutral = new double[size];
        openIn = new double[size];
        hazard = new double[size];
        hazardSuccess = new double[size];
        hazardFailure = new double[size];
        hazardNeutral = new double[size];
        survivalAtEdge = new double[size];
        eventualSuccess = new double[size];
        eventualFailure = new double[size];
        estimate(1.0);
    }

    public Config config() {
        return config;
    }

    // --- observations ---

    /**
     * An attempt became indeterminate at {@code timeMillis}. Returns false (and ignores it) for an
     * unknown PSP; an unknown bank is pooled at the PSP level.
     */
    public boolean start(long attemptId, String psp, String bank, Kind kind, long timeMillis) {
        Integer p = pspIndex.get(psp);
        if (p == null) {
            return false;
        }
        Integer b = bankIndex.get(bank);
        start(attemptId, p, b == null ? -1 : b, kind, timeMillis);
        return true;
    }

    /** Index form of {@link #start(long, String, String, Kind, long)}; {@code bank} -1 when unknown. */
    void start(long attemptId, int psp, int bank, Kind kind, long timeMillis) {
        tick(timeMillis);
        if (open.containsKey(attemptId)) {
            throw new IllegalStateException("attempt " + attemptId + " is already open");
        }
        if (reference == Long.MIN_VALUE) {
            reference = timeMillis;
        }
        if ((timeMillis - reference) / config.halfLifeMillis() > REBASE_HALF_LIVES) {
            rebase(timeMillis);
        }
        int k = kind.ordinal();
        int[] cells = bank < 0
                ? new int[] {globalCell(k), pspCell(psp, k)}
                : new int[] {globalCell(k), pspCell(psp, k), bankCell(psp, bank, k)};
        Open o = new Open(cells, timeMillis,
                StrictMath.pow(2.0, (timeMillis - reference) / config.halfLifeMillis()));
        open.put(attemptId, o);
        add(entered, o, 0);
    }

    /**
     * The router learned the final outcome of an open attempt. Returns false (and ignores it) when the
     * attempt is not open: never started here, or already resolved.
     */
    public boolean resolve(long attemptId, Outcome outcome, long timeMillis) {
        if (!outcome.isFinal()) {
            throw new IllegalArgumentException("not a final outcome: " + outcome.kind());
        }
        tick(timeMillis);
        Open o = open.remove(attemptId);
        if (o == null) {
            return false;
        }
        advance(o, timeMillis);
        double[] events = switch (outcome) {
            case Outcome.Success s -> succeeded;
            case Outcome.TechnicalDecline d -> failed;
            default -> neutral;
        };
        add(events, o, o.bin);
        return true;
    }

    /** Attempts started and not yet resolved. */
    public int openCount() {
        return open.size();
    }

    // --- estimates ---

    /** Moves open attempts across the bin edges they have reached and recomputes every estimate as of {@code now}. */
    public void update(long nowMillis) {
        tick(nowMillis);
        Arrays.fill(openIn, 0);
        for (Open o : open.values()) {
            advance(o, nowMillis);
            add(openIn, o, o.bin);
        }
        estimate(reference == Long.MIN_VALUE ? 1.0
                : StrictMath.pow(2.0, -(nowMillis - reference) / config.halfLifeMillis()));
    }

    /** S(a): probability the outcome is still unknown at age {@code ageMillis}, as of the last update. */
    public double survival(String psp, String bank, Kind kind, long ageMillis) {
        return survival(cellOf(psp, bank, kind), ageMillis);
    }

    /** q(a): probability an attempt still unknown at age {@code ageMillis} eventually succeeds. */
    public double eventualSuccess(String psp, String bank, Kind kind, long ageMillis) {
        return eventualSuccess(cellOf(psp, bank, kind), ageMillis);
    }

    /** Probability an attempt still unknown at age {@code ageMillis} eventually fails technically. */
    public double eventualFailure(String psp, String bank, Kind kind, long ageMillis) {
        return eventualFailure(cellOf(psp, bank, kind), ageMillis);
    }

    double survival(int cell, long ageMillis) {
        int j = bin(ageMillis);
        int i = cell * bins + j;
        if (j == bins - 1) {
            return survivalAtEdge[i];
        }
        double within = (double) (Math.max(0, ageMillis) - edges[j]) / (edges[j + 1] - edges[j]);
        return survivalAtEdge[i] * StrictMath.pow(1 - hazard[i], within);
    }

    double eventualSuccess(int cell, long ageMillis) {
        return eventualSuccess[cell * bins + bin(ageMillis)];
    }

    double eventualFailure(int cell, long ageMillis) {
        return eventualFailure[cell * bins + bin(ageMillis)];
    }

    /** The finest cell for (PSP, bank, kind); bank -1 means the PSP level, psp -1 the global level. */
    int cell(int psp, int bank, Kind kind) {
        int k = kind.ordinal();
        if (psp < 0) {
            return globalCell(k);
        }
        return bank < 0 ? pspCell(psp, k) : bankCell(psp, bank, k);
    }

    private int cellOf(String psp, String bank, Kind kind) {
        Integer p = pspIndex.get(psp);
        Integer b = bankIndex.get(bank);
        return cell(p == null ? -1 : p, p == null || b == null ? -1 : b, kind);
    }

    private int globalCell(int k) {
        return k;
    }

    private int pspCell(int p, int k) {
        return KINDS + p * KINDS + k;
    }

    private int bankCell(int p, int b, int k) {
        return KINDS * (1 + pspCount) + (p * bankCount + b) * KINDS + k;
    }

    private int parent(int cell) {
        if (cell < KINDS) {
            return -1;
        }
        if (cell < KINDS * (1 + pspCount)) {
            return cell % KINDS; // global cell of the same kind
        }
        int rel = cell - KINDS * (1 + pspCount);
        int k = rel % KINDS;
        int p = rel / KINDS / bankCount;
        return pspCell(p, k);
    }

    /** Hazards with pooling, then q and S per bin. Parents come before children in cell order. */
    private void estimate(double scale) {
        double m = config.priorStrength();
        int cells = hazard.length / bins;
        for (int c = 0; c < cells; c++) {
            int parent = parent(c);
            for (int j = 0; j < bins; j++) {
                int i = c * bins + j;
                double ps;
                double pf;
                double pn;
                if (parent < 0) {
                    ps = config.priorHazard() * config.priorSuccess();
                    pf = config.priorHazard() * (1 - config.priorSuccess());
                    pn = 0;
                } else {
                    int pi = parent * bins + j;
                    ps = hazardSuccess[pi];
                    pf = hazardFailure[pi];
                    pn = hazardNeutral[pi];
                }
                double atRisk = Math.max(0, entered[i] - 0.5 * openIn[i]) * scale;
                double denominator = atRisk + m;
                double hs = (succeeded[i] * scale + m * ps) / denominator;
                double hf = (failed[i] * scale + m * pf) / denominator;
                double hn = (neutral[i] * scale + m * pn) / denominator;
                double h = hs + hf + hn;
                if (h > 1) { // only through rounding
                    hs /= h;
                    hf /= h;
                    hn /= h;
                    h = 1;
                }
                hazardSuccess[i] = hs;
                hazardFailure[i] = hf;
                hazardNeutral[i] = hn;
                hazard[i] = h;
            }
            int last = c * bins + bins - 1;
            eventualSuccess[last] = hazardSuccess[last] / hazard[last];
            eventualFailure[last] = hazardFailure[last] / hazard[last];
            for (int j = bins - 2; j >= 0; j--) {
                int i = c * bins + j;
                eventualSuccess[i] = hazardSuccess[i] + (1 - hazard[i]) * eventualSuccess[i + 1];
                eventualFailure[i] = hazardFailure[i] + (1 - hazard[i]) * eventualFailure[i + 1];
            }
            survivalAtEdge[c * bins] = 1;
            for (int j = 1; j < bins; j++) {
                int i = c * bins + j;
                survivalAtEdge[i] = survivalAtEdge[i - 1] * (1 - hazard[i - 1]);
            }
        }
    }

    private int bin(long ageMillis) {
        int j = Arrays.binarySearch(edges, Math.max(0, ageMillis));
        return j >= 0 ? j : -j - 2;
    }

    /** Enters every bin whose lower edge the attempt's age has reached by {@code now}. */
    private void advance(Open o, long nowMillis) {
        long age = nowMillis - o.start;
        while (o.bin + 1 < bins && age >= edges[o.bin + 1]) {
            o.bin++;
            add(entered, o, o.bin);
        }
    }

    private void add(double[] counts, Open o, int bin) {
        for (int c : o.cells) {
            counts[c * bins + bin] += o.weight;
        }
    }

    private void tick(long timeMillis) {
        if (timeMillis < lastTime) {
            throw new IllegalArgumentException("time went backwards: " + timeMillis + " < " + lastTime);
        }
        lastTime = timeMillis;
    }

    private void rebase(long newReference) {
        double f = StrictMath.pow(2.0, -(newReference - reference) / config.halfLifeMillis());
        for (double[] a : new double[][] {entered, succeeded, failed, neutral, openIn}) {
            for (int i = 0; i < a.length; i++) {
                a[i] *= f;
            }
        }
        for (Open o : open.values()) {
            o.weight *= f;
        }
        reference = newReference;
    }
}
