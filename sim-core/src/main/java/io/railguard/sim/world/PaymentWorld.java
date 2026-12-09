package io.railguard.sim.world;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.sim.dist.Categorical;
import io.railguard.sim.dist.LogNormal;
import io.railguard.sim.engine.Rngs;
import io.railguard.sim.engine.Simulation;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.time.VirtualClock;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;

/**
 * One simulated day: payment intents arrive, a {@link PspSelector} picks a PSP, the PSP responds
 * after its latency, pending and timed-out attempts resolve later and are reported by webhooks that
 * may be lost, and the {@link StatusApi} answers status checks.
 *
 * <p>Each intent makes one attempt. All of an attempt's randomness is drawn when it is created, from
 * per-component streams, so the run is a pure function of (scenario, seed, selector). Not
 * thread-safe; a run is single-threaded.
 */
public final class PaymentWorld {

    private final Scenario scenario;
    private final Simulation simulation;
    private final LocalCalendar calendar;
    private final OutcomeModel model;
    private final IncidentSchedule incidents;
    private final StatusApi statusApi;
    private final ArrivalProcess arrivals;
    private final PspSelector selector;
    private final ObservationListener listener;
    private final ResultHasher hasher;
    private final CalibrationStats stats;

    private final List<String> pspIds;
    private final List<String> bankIds;
    private final PaymentMethod[] methods;
    private final LogNormal[] methodAmount;
    private final long[] bandMin;
    private final Categorical methodPick;
    private final Categorical bankPick;
    private final double webhookProbability;
    private final LogNormal webhookDelay;
    private final long drainMillis;

    private final SplittableRandom intentRng;
    private final SplittableRandom outcomeRng;
    private final SplittableRandom latencyRng;
    private final SplittableRandom resolutionRng;
    private final SplittableRandom webhookRng;

    private long nextIntentId = 1;
    private long nextAttemptId = 1;
    private long intents;
    private boolean ran;

    public PaymentWorld(Scenario scenario, long seed, PspSelector.Factory selectorFactory,
            ObservationListener listener) {
        this.scenario = Objects.requireNonNull(scenario, "scenario");
        this.listener = Objects.requireNonNull(listener, "listener");
        Rngs rngs = new Rngs(seed);
        this.simulation = new Simulation(new VirtualClock(scenario.startMillis()));
        this.calendar = LocalCalendar.of(scenario);
        this.model = new OutcomeModel(scenario);
        this.incidents = IncidentSchedule.of(scenario);
        this.statusApi = new StatusApi(scenario.banks(), scenario.statusApiOverload(), incidents, simulation.clock());
        this.arrivals = new ArrivalProcess(scenario, calendar, rngs.stream("arrivals"));
        this.pspIds = scenario.psps().stream().map(Scenario.PspSpec::id).toList();
        this.bankIds = scenario.banks().stream().map(Scenario.BankSpec::id).toList();
        this.selector = selectorFactory.create(pspIds, rngs);
        this.hasher = new ResultHasher(pspIds, bankIds);
        this.stats = new CalibrationStats(pspIds.size(), bankIds.size(), scenario.methods().size());

        this.methods = scenario.methods().stream().map(Scenario.MethodSpec::method).toArray(PaymentMethod[]::new);
        this.methodAmount = scenario.methods().stream().map(Scenario.MethodSpec::amountPaise).toArray(LogNormal[]::new);
        this.bandMin = scenario.amountBands().stream().mapToLong(Scenario.AmountBand::minPaise).toArray();
        this.methodPick = new Categorical(scenario.methods().stream().mapToDouble(Scenario.MethodSpec::share).toArray());
        this.bankPick = new Categorical(scenario.banks().stream().mapToDouble(Scenario.BankSpec::share).toArray());
        this.webhookProbability = scenario.webhooks().deliveryProbability();
        this.webhookDelay = scenario.webhooks().delayMs();
        this.drainMillis = scenario.psps().stream().mapToLong(Scenario.PspSpec::timeoutMs).max().orElseThrow();

        this.intentRng = rngs.stream("intents");
        this.outcomeRng = rngs.stream("outcomes");
        this.latencyRng = rngs.stream("latency");
        this.resolutionRng = rngs.stream("resolution");
        this.webhookRng = rngs.stream("webhooks");
    }

    /**
     * Runs the arrival window, then keeps going for the longest PSP timeout so every attempt gets its
     * response. Webhooks due after that are not delivered. Can be called once.
     */
    public void run() {
        if (ran) {
            throw new IllegalStateException("a world runs once");
        }
        ran = true;
        scheduleNextArrival();
        simulation.runUntil(scenario.endMillis() + drainMillis);
    }

    public Scenario scenario() {
        return scenario;
    }

    public Simulation simulation() {
        return simulation;
    }

    public StatusApi statusApi() {
        return statusApi;
    }

    public LocalCalendar calendar() {
        return calendar;
    }

    public List<String> pspIds() {
        return pspIds;
    }

    public List<String> bankIds() {
        return bankIds;
    }

    public CalibrationStats stats() {
        return stats;
    }

    /** Payment intents that arrived. */
    public long intents() {
        return intents;
    }

    /** SHA-256 of the run's canonical event record. Call once, after {@link #run()}. */
    public String resultsSha256() {
        return hasher.finish();
    }

    public long hashedRecords() {
        return hasher.records();
    }

    private void scheduleNextArrival() {
        long at = arrivals.next();
        if (at >= 0) {
            simulation.schedule(at, this::onArrival);
        }
    }

    private void onArrival() {
        long now = simulation.now();
        intents++;
        int m = methodPick.sample(intentRng);
        long amount = methodAmount[m].sampleLong(intentRng, 100);
        int band = bandOf(amount);
        int bank = bankPick.sample(intentRng);
        int hour = calendar.hourOfDay(now);
        boolean peak = calendar.isPeak(now);
        PaymentContext context = new PaymentContext(nextIntentId++, methods[m], amount, band, bankIds.get(bank), hour);

        int psp = pspIndex(selector.choose(context));
        Attempt a = new Attempt(nextAttemptId++, context.intentId(), psp, bank, methods[m], band, amount, now);
        Conditions c = incidents.conditions(psp, bank, m, now);
        a.response = model.sampleResponse(psp, bank, m, band, peak, statusApi.isOverloaded(bank), c, outcomeRng);
        switch (a.response) {
            case Outcome.Timeout t -> {
                a.respondAt = now + model.timeoutMs(psp);
                a.trueOutcome = model.sampleTrueOutcome(a.response, bank, m, c, resolutionRng);
                a.resolvedAt = a.respondAt;
            }
            case Outcome.Pending p -> {
                a.respondAt = now + model.sampleLatency(psp, c, latencyRng);
                a.trueOutcome = model.sampleTrueOutcome(a.response, bank, m, c, resolutionRng);
                a.resolvedAt = a.respondAt + model.samplePendingDelay(bank, c, resolutionRng);
            }
            default -> {
                a.respondAt = now + model.sampleLatency(psp, c, latencyRng);
                a.trueOutcome = a.response;
                a.resolvedAt = a.respondAt;
            }
        }
        if (a.isIndeterminate() && webhookRng.nextDouble() < webhookProbability) {
            a.webhookAt = a.resolvedAt + webhookDelay.sampleLong(webhookRng, 1);
        }
        stats.recordAttempt(a, m, hour, peak);
        simulation.schedule(a.respondAt, () -> onResponse(a));
        scheduleNextArrival();
    }

    private void onResponse(Attempt a) {
        hasher.recordResponse(a);
        if (a.isIndeterminate()) {
            statusApi.register(a);
            if (a.webhookAt != Attempt.NO_WEBHOOK) {
                simulation.schedule(a.webhookAt, () -> onWebhook(a));
            }
        }
        listener.onObservation(observation(a, Observation.Source.RESPONSE, a.respondAt, a.response));
    }

    private void onWebhook(Attempt a) {
        hasher.recordWebhook(a);
        stats.recordWebhookDelivered();
        listener.onObservation(observation(a, Observation.Source.WEBHOOK, a.webhookAt, a.trueOutcome));
    }

    private Observation observation(Attempt a, Observation.Source source, long time,
            Outcome outcome) {
        return new Observation(time, source, a.id, a.intentId, pspIds.get(a.psp), bankIds.get(a.bank), a.method,
                outcome);
    }

    private int bandOf(long amountPaise) {
        int band = 0;
        while (band + 1 < bandMin.length && amountPaise >= bandMin[band + 1]) {
            band++;
        }
        return band;
    }

    private int pspIndex(String id) {
        int index = pspIds.indexOf(id);
        if (index < 0) {
            throw new IllegalStateException("selector chose unknown PSP " + id);
        }
        return index;
    }
}
