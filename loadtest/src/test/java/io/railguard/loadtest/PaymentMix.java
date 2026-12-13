package io.railguard.loadtest;

import io.railguard.core.outcome.DeclineCode;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.sim.dist.Categorical;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.scenario.ScenarioLoader;
import io.railguard.sim.world.OutcomeModel;
import java.nio.file.Path;
import java.util.List;
import java.util.SplittableRandom;

/**
 * The traffic the load test sends, drawn from the simulator's baseline world (the world the service's
 * defaults copy): method, amount and bank per intent as {@code PaymentWorld} draws them, and each
 * attempt's response from the same {@link OutcomeModel}, at off-peak rates without overload. A pending
 * or timed-out attempt gets its true outcome by webhook after a delay compressed to 2–20 s, so the test
 * leaves nothing open; the simulator's pending delays are minutes to hours.
 *
 * <p>Every draw comes from a {@link SplittableRandom} seeded by (seed, intent number, attempt), so the
 * same seed gives the same mix whatever the arrival timing.
 */
final class PaymentMix {

    static final long MIN_WEBHOOK_DELAY_MS = 2_000;
    static final long MAX_WEBHOOK_DELAY_MS = 20_000;

    /** One payment: what {@code POST /v1/route} gets. */
    record Intent(PaymentMethod method, long amountPaise, int methodIndex, int band, int bankIndex, String bank) {}

    /**
     * One attempt's outcome: the PSP response for {@code POST /v1/outcomes} and, for pending or timeout,
     * the final outcome a webhook delivers after {@code webhookDelayMs}.
     */
    record Attempt(Outcome response, long latencyMs, Outcome finalOutcome, long webhookDelayMs) {

        boolean needsWebhook() {
            return !response.isFinal();
        }
    }

    private final Scenario scenario;
    private final OutcomeModel model;
    private final long seed;
    private final Categorical methodPick;
    private final Categorical bankPick;
    private final long[] bandMin;
    private final List<String> pspIds;

    PaymentMix(Scenario scenario, long seed) {
        this.scenario = scenario;
        this.model = new OutcomeModel(scenario);
        this.seed = seed;
        this.methodPick = new Categorical(scenario.methods().stream().mapToDouble(Scenario.MethodSpec::share).toArray());
        this.bankPick = new Categorical(scenario.banks().stream().mapToDouble(Scenario.BankSpec::share).toArray());
        this.bandMin = scenario.amountBands().stream().mapToLong(Scenario.AmountBand::minPaise).toArray();
        this.pspIds = scenario.psps().stream().map(Scenario.PspSpec::id).toList();
    }

    /** The baseline world from {@code <repoRoot>/scenarios/baseline.yaml}. */
    static PaymentMix baseline(Path repoRoot, long seed) {
        return new PaymentMix(new ScenarioLoader().load(repoRoot.resolve("scenarios").resolve("baseline.yaml")), seed);
    }

    List<String> banks() {
        return scenario.banks().stream().map(Scenario.BankSpec::id).toList();
    }

    List<String> psps() {
        return pspIds;
    }

    /** The {@code n}-th intent of the run. */
    Intent intent(long n) {
        SplittableRandom rng = rng(n, 0);
        int m = methodPick.sample(rng);
        long amount = scenario.methods().get(m).amountPaise().sampleLong(rng, 100);
        int bank = bankPick.sample(rng);
        return new Intent(scenario.methods().get(m).method(), amount, m, bandOf(amount), bank,
                scenario.banks().get(bank).id());
    }

    /** Attempt {@code attemptNumber} (from 1) of intent {@code n}, routed to {@code psp}. */
    Attempt attempt(long n, int attemptNumber, Intent intent, String psp) {
        int p = pspIds.indexOf(psp);
        if (p < 0) {
            throw new IllegalArgumentException("unknown PSP " + psp + "; the baseline world has " + pspIds);
        }
        SplittableRandom rng = rng(n, attemptNumber);
        Outcome response = model.sampleResponse(p, intent.bankIndex(), intent.methodIndex(), intent.band(), false,
                false, rng);
        long latency = model.sampleLatency(p, rng);
        if (response.isFinal()) {
            return new Attempt(response, latency, null, 0);
        }
        Outcome truth = model.sampleTrueOutcome(response, intent.bankIndex(), intent.methodIndex(), rng);
        long delay = rng.nextLong(MIN_WEBHOOK_DELAY_MS, MAX_WEBHOOK_DELAY_MS + 1);
        return new Attempt(response, latency, truth, delay);
    }

    /** The decline code the API takes for {@code outcome}, or null for non-declines. */
    static String declineCode(Outcome outcome) {
        DeclineCode code = switch (outcome) {
            case Outcome.BusinessDecline d -> d.code();
            case Outcome.TechnicalDecline d -> d.code();
            default -> null;
        };
        return code == null ? null : code.code();
    }

    private SplittableRandom rng(long n, int attempt) {
        // distinct, well-mixed seeds per (run seed, intent, attempt); SplittableRandom mixes the state again
        long s = seed * 0x9E3779B97F4A7C15L + n * 0xBF58476D1CE4E5B9L + attempt * 0x94D049BB133111EBL;
        return new SplittableRandom(s);
    }

    private int bandOf(long amountPaise) {
        int band = 0;
        while (band + 1 < bandMin.length && amountPaise >= bandMin[band + 1]) {
            band++;
        }
        return band;
    }
}
