package io.railguard.sim.world;

import io.railguard.core.outcome.DeclineCode;
import io.railguard.core.outcome.DeclineCode.Category;
import io.railguard.core.outcome.DeclineCode.Network;
import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.sim.dist.LogNormal;
import io.railguard.sim.dist.LogNormalMixture;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.Scenario.BankSpec;
import io.railguard.sim.scenario.Scenario.MethodSpec;
import io.railguard.sim.scenario.Scenario.PspSpec;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Per-attempt outcome probabilities, from the scenario. PSP, bank and method are indices into the
 * scenario's lists. Immutable; all randomness comes from the generator passed in.
 *
 * <p>Response categories are drawn with one uniform number against disjoint intervals in this order:
 * timeout, business decline, PSP-side technical decline, bank-side technical decline, pending,
 * success. If the probabilities ever sum above 1 the later categories are truncated. Incident effects
 * arrive as {@link Conditions}, fixed when the attempt is created; {@link Conditions#NONE} is the
 * scenario's base behaviour.
 */
public final class OutcomeModel {

    private final double[] pspTimeout;
    private final long[] pspTimeoutMs;
    private final LogNormal[] pspLatency;
    private final double[][] pspTech; // [psp][method]
    private final double[] pspPending;
    private final double[] bankTech;
    private final double[] bankPending;
    private final double[] bankPendingSuccess;
    private final LogNormalMixture[] bankPendingDelay;
    private final double[] methodBusiness;
    private final double[] methodPending;
    private final Network[] methodNetwork;
    private final double[] bandBusiness;
    private final double peakTechMultiplier;
    private final double timeoutTrueSuccess;
    private final double overloadTechMultiplier;
    private final double overloadTimeoutAdd;
    private final List<DeclineCode>[][] codes = codeTable();

    public OutcomeModel(Scenario scenario) {
        List<PspSpec> psps = scenario.psps();
        List<BankSpec> banks = scenario.banks();
        List<MethodSpec> methods = scenario.methods();
        int p = psps.size();
        int b = banks.size();
        int m = methods.size();
        pspTimeout = new double[p];
        pspTimeoutMs = new long[p];
        pspLatency = new LogNormal[p];
        pspTech = new double[p][m];
        pspPending = new double[p];
        for (int i = 0; i < p; i++) {
            PspSpec psp = psps.get(i);
            pspTimeout[i] = psp.timeoutRate();
            pspTimeoutMs[i] = psp.timeoutMs();
            pspLatency[i] = psp.latencyMs();
            pspPending[i] = psp.pendingMultiplier();
            for (int j = 0; j < m; j++) {
                pspTech[i][j] = psp.techDeclineRate().get(methods.get(j).method());
            }
        }
        bankTech = new double[b];
        bankPending = new double[b];
        bankPendingSuccess = new double[b];
        bankPendingDelay = new LogNormalMixture[b];
        for (int i = 0; i < b; i++) {
            BankSpec bank = banks.get(i);
            bankTech[i] = bank.techDeclineRate();
            bankPending[i] = bank.pendingRate();
            bankPendingSuccess[i] = bank.pendingSuccessProbability();
            bankPendingDelay[i] = new LogNormalMixture(
                    bank.pendingDelayMs().stream().mapToDouble(Scenario.MixtureComponent::weight).toArray(),
                    bank.pendingDelayMs().stream().map(Scenario.MixtureComponent::distribution).toList());
        }
        methodBusiness = new double[m];
        methodPending = new double[m];
        methodNetwork = new Network[m];
        for (int j = 0; j < m; j++) {
            methodBusiness[j] = methods.get(j).businessDeclineRate();
            methodPending[j] = methods.get(j).pendingMultiplier();
            methodNetwork[j] = methods.get(j).method().network();
        }
        bandBusiness = scenario.amountBands().stream()
                .mapToDouble(Scenario.AmountBand::businessDeclineMultiplier).toArray();
        peakTechMultiplier = scenario.outcomes().peakTechDeclineMultiplier();
        timeoutTrueSuccess = scenario.outcomes().timeoutTrueSuccessProbability();
        overloadTechMultiplier = scenario.statusApiOverload().techDeclineMultiplier();
        overloadTimeoutAdd = scenario.statusApiOverload().timeoutRateAdd();
    }

    /**
     * Draws the PSP's synchronous response.
     *
     * @param peak       the attempt starts inside a peak window
     * @param overloaded the bank's status API is overloaded
     */
    public Outcome sampleResponse(int psp, int bank, int method, int band, boolean peak, boolean overloaded,
            RandomGenerator rng) {
        return sampleResponse(psp, bank, method, band, peak, overloaded, Conditions.NONE, rng);
    }

    /** Draws the PSP's synchronous response under incident {@code conditions}. */
    public Outcome sampleResponse(int psp, int bank, int method, int band, boolean peak, boolean overloaded,
            Conditions conditions, RandomGenerator rng) {
        double u = rng.nextDouble();
        double edge = timeoutEdge(psp, overloaded, conditions);
        if (u < edge) {
            return Outcome.TIMEOUT;
        }
        edge += businessRate(method, band);
        if (u < edge) {
            return new Outcome.BusinessDecline(pick(methodNetwork[method], Category.BUSINESS, rng));
        }
        edge += pspTechRate(psp, method, peak, conditions);
        if (u < edge) {
            return new Outcome.TechnicalDecline(pick(Network.PSP, Category.TECHNICAL, rng));
        }
        edge += bankTechRate(bank, overloaded, conditions);
        if (u < edge) {
            return new Outcome.TechnicalDecline(pick(methodNetwork[method], Category.TECHNICAL, rng));
        }
        edge += pendingRate(psp, bank, method, conditions);
        if (u < edge) {
            return Outcome.PENDING;
        }
        return Outcome.SUCCESS;
    }

    /**
     * Ground truth: probability that an attempt with these inputs eventually moves money (immediate
     * success, or pending or timed out and finally successful). Uses the same intervals and truncation
     * as {@link #sampleResponse}. For evaluation only; never shown to a router.
     */
    public double successProbability(int psp, int bank, int method, int band, boolean peak, boolean overloaded,
            Conditions conditions) {
        double timeoutEnd = Math.min(1, timeoutEdge(psp, overloaded, conditions));
        double businessEnd = Math.min(1, timeoutEnd + businessRate(method, band));
        double pspTechEnd = Math.min(1, businessEnd + pspTechRate(psp, method, peak, conditions));
        double bankTechEnd = Math.min(1, pspTechEnd + bankTechRate(bank, overloaded, conditions));
        double pendingEnd = Math.min(1, bankTechEnd + pendingRate(psp, bank, method, conditions));
        double pending = pendingEnd - bankTechEnd;
        double success = 1 - pendingEnd;
        return success + pending * pendingSuccess(bank, conditions) + timeoutEnd * timeoutTrueSuccess;
    }

    /** Draws the hidden final outcome of a pending or timed-out attempt. */
    public Outcome sampleTrueOutcome(Outcome response, int bank, int method, RandomGenerator rng) {
        return sampleTrueOutcome(response, bank, method, Conditions.NONE, rng);
    }

    /** Draws the hidden final outcome of a pending or timed-out attempt under incident {@code conditions}. */
    public Outcome sampleTrueOutcome(Outcome response, int bank, int method, Conditions conditions,
            RandomGenerator rng) {
        double success = switch (response) {
            case Outcome.Pending p -> pendingSuccess(bank, conditions);
            case Outcome.Timeout t -> timeoutTrueSuccess;
            default -> throw new IllegalArgumentException("response is already final: " + response.kind());
        };
        if (rng.nextDouble() < success) {
            return Outcome.SUCCESS;
        }
        return new Outcome.TechnicalDecline(pick(methodNetwork[method], Category.TECHNICAL, rng));
    }

    /** Response latency in ms, at least 1 and below the PSP's timeout. */
    public long sampleLatency(int psp, RandomGenerator rng) {
        return sampleLatency(psp, Conditions.NONE, rng);
    }

    /** Response latency in ms under incident {@code conditions}, at least 1 and below the PSP's timeout. */
    public long sampleLatency(int psp, Conditions conditions, RandomGenerator rng) {
        long latency = pspLatency[psp].sampleLong(rng, 1);
        if (conditions.latencyMultiplier() != 1) {
            latency = Math.max(1, Math.round(latency * conditions.latencyMultiplier()));
        }
        return Math.min(latency, pspTimeoutMs[psp] - 1);
    }

    /** Time from a pending response to the true outcome, in ms (at least 1). */
    public long samplePendingDelay(int bank, RandomGenerator rng) {
        return samplePendingDelay(bank, Conditions.NONE, rng);
    }

    /** Time from a pending response to the true outcome under incident {@code conditions}, in ms (at least 1). */
    public long samplePendingDelay(int bank, Conditions conditions, RandomGenerator rng) {
        long delay = bankPendingDelay[bank].sampleLong(rng, 1);
        if (conditions.pendingDelayMultiplier() != 1) {
            delay = Math.max(1, Math.round(delay * conditions.pendingDelayMultiplier()));
        }
        return delay;
    }

    private double timeoutEdge(int psp, boolean overloaded, Conditions c) {
        return pspTimeout[psp] + (overloaded ? overloadTimeoutAdd : 0) + c.timeoutAdd();
    }

    private double businessRate(int method, int band) {
        return methodBusiness[method] * bandBusiness[band];
    }

    private double pspTechRate(int psp, int method, boolean peak, Conditions c) {
        return pspTech[psp][method] * (peak ? peakTechMultiplier : 1) + c.pspTechAdd();
    }

    private double bankTechRate(int bank, boolean overloaded, Conditions c) {
        return bankTech[bank] * (overloaded ? overloadTechMultiplier : 1) + c.bankTechAdd();
    }

    private double pendingRate(int psp, int bank, int method, Conditions c) {
        return bankPending[bank] * methodPending[method] * pspPending[psp] + c.pendingAdd();
    }

    private double pendingSuccess(int bank, Conditions c) {
        return c.overridesPendingSuccess() ? c.pendingSuccess() : bankPendingSuccess[bank];
    }

    public long timeoutMs(int psp) {
        return pspTimeoutMs[psp];
    }

    /** Index of {@code method} in the scenario's method list. */
    static int methodIndex(Scenario scenario, PaymentMethod method) {
        for (int j = 0; j < scenario.methods().size(); j++) {
            if (scenario.methods().get(j).method() == method) {
                return j;
            }
        }
        throw new IllegalArgumentException("method not in scenario: " + method);
    }

    private DeclineCode pick(Network network, Category category, RandomGenerator rng) {
        List<DeclineCode> candidates = codes[network.ordinal()][category.ordinal()];
        return candidates.get(rng.nextInt(candidates.size()));
    }

    @SuppressWarnings("unchecked")
    private static List<DeclineCode>[][] codeTable() {
        List<DeclineCode>[][] table = new List[Network.values().length][Category.values().length];
        for (Network n : Network.values()) {
            for (Category c : Category.values()) {
                table[n.ordinal()][c.ordinal()] = DeclineCodes.of(n, c);
            }
        }
        return table;
    }
}
