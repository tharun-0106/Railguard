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
 * success. If the probabilities ever sum above 1 the later categories are truncated.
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
        double u = rng.nextDouble();
        double edge = pspTimeout[psp] + (overloaded ? overloadTimeoutAdd : 0);
        if (u < edge) {
            return Outcome.TIMEOUT;
        }
        edge += methodBusiness[method] * bandBusiness[band];
        if (u < edge) {
            return new Outcome.BusinessDecline(pick(methodNetwork[method], Category.BUSINESS, rng));
        }
        edge += pspTech[psp][method] * (peak ? peakTechMultiplier : 1);
        if (u < edge) {
            return new Outcome.TechnicalDecline(pick(Network.PSP, Category.TECHNICAL, rng));
        }
        edge += bankTech[bank] * (overloaded ? overloadTechMultiplier : 1);
        if (u < edge) {
            return new Outcome.TechnicalDecline(pick(methodNetwork[method], Category.TECHNICAL, rng));
        }
        edge += bankPending[bank] * methodPending[method] * pspPending[psp];
        if (u < edge) {
            return Outcome.PENDING;
        }
        return Outcome.SUCCESS;
    }

    /** Draws the hidden final outcome of a pending or timed-out attempt. */
    public Outcome sampleTrueOutcome(Outcome response, int bank, int method, RandomGenerator rng) {
        double success = switch (response) {
            case Outcome.Pending p -> bankPendingSuccess[bank];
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
        return Math.min(pspLatency[psp].sampleLong(rng, 1), pspTimeoutMs[psp] - 1);
    }

    /** Time from a pending response to the true outcome, in ms (at least 1). */
    public long samplePendingDelay(int bank, RandomGenerator rng) {
        return bankPendingDelay[bank].sampleLong(rng, 1);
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
