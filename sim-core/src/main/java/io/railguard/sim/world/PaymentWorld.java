package io.railguard.sim.world;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.Decision;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.sim.audit.AuditTrail;
import io.railguard.sim.dist.Categorical;
import io.railguard.sim.dist.LogNormal;
import io.railguard.sim.engine.Rngs;
import io.railguard.sim.engine.Simulation;
import io.railguard.sim.metrics.RunMetrics;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.time.VirtualClock;
import io.railguard.sim.truth.GroundTruth;
import io.railguard.sim.truth.GroundTruthRecorder;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.function.Consumer;

/**
 * One simulated day: payment intents arrive, a {@link SimRouter} picks a PSP, the PSP responds after
 * its latency, pending and timed-out attempts resolve later and are reported by webhooks that may be
 * lost, and the {@link StatusApi} answers status checks the router asks for. The router may start
 * further attempts of an intent (cascade) and call the status API through {@link RouterActions}.
 *
 * <p>The world enforces none of the invariants of DESIGN §5: it reports every step to an
 * {@link AuditTrail}, and the auditor decides. All of an attempt's randomness is drawn when it is
 * created, from per-component streams, so the run is a pure function of (scenario, seed, router).
 * Not thread-safe; a run is single-threaded.
 */
public final class PaymentWorld {

    private final Scenario scenario;
    private final Simulation simulation;
    private final LocalCalendar calendar;
    private final OutcomeModel model;
    private final IncidentSchedule incidents;
    private final StatusApi statusApi;
    private final ArrivalProcess arrivals;
    private final SimRouter router;
    private final ObservationListener listener;
    private final AuditTrail audit;
    private final GroundTruthRecorder truth;
    private final ResultHasher hasher;
    private final CalibrationStats stats;
    private final RunMetrics metrics;
    private final Actions actions = new Actions();

    private final List<String> pspIds;
    private final List<String> bankIds;
    private final PaymentMethod[] methods;
    private final LogNormal[] methodAmount;
    private final long[] bandMin;
    private final long[] pspFee;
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

    // per intent, indexed by intent id (ids are sequential from 1)
    private byte[] intentMethod = new byte[1 << 16];
    private byte[] intentBand = new byte[1 << 16];
    private short[] intentBank = new short[1 << 16];
    private long[] intentAmount = new long[1 << 16];
    private int[] intentAttempts = new int[1 << 16];

    private long nextIntentId = 1;
    private long nextAttemptId = 1;
    private long intents;
    private long attempts;
    private long statusChecks;
    private boolean ran;

    /** A world whose run is not audited (see {@link io.railguard.sim.run.SimulationRunner} for audited runs). */
    public PaymentWorld(Scenario scenario, long seed, SimRouter.Factory routerFactory, ObservationListener listener) {
        this(scenario, seed, routerFactory, listener, AuditTrail.NONE);
    }

    public PaymentWorld(Scenario scenario, long seed, SimRouter.Factory routerFactory, ObservationListener listener,
            AuditTrail audit) {
        this.scenario = Objects.requireNonNull(scenario, "scenario");
        this.listener = Objects.requireNonNull(listener, "listener");
        this.audit = Objects.requireNonNull(audit, "audit");
        Rngs rngs = new Rngs(seed);
        this.simulation = new Simulation(new VirtualClock(scenario.startMillis()));
        this.calendar = LocalCalendar.of(scenario);
        this.model = new OutcomeModel(scenario);
        this.incidents = IncidentSchedule.of(scenario);
        this.statusApi = new StatusApi(scenario.banks(), scenario.statusApiOverload(), incidents, simulation.clock());
        this.arrivals = new ArrivalProcess(scenario, calendar, rngs.stream("arrivals"));
        this.pspIds = scenario.psps().stream().map(Scenario.PspSpec::id).toList();
        this.bankIds = scenario.banks().stream().map(Scenario.BankSpec::id).toList();
        this.router = Objects.requireNonNull(routerFactory.create(pspIds, rngs), "router");
        this.truth = new GroundTruthRecorder(scenario, simulation, model, incidents, calendar, statusApi, audit);
        this.hasher = new ResultHasher(pspIds, bankIds);
        this.stats = new CalibrationStats(pspIds.size(), bankIds.size(), scenario.methods().size());
        this.metrics = new RunMetrics(scenario.startMillis(), scenario.durationHours() * 60, scenario.methods().size(),
                bankIds.size());

        this.methods = scenario.methods().stream().map(Scenario.MethodSpec::method).toArray(PaymentMethod[]::new);
        this.methodAmount = scenario.methods().stream().map(Scenario.MethodSpec::amountPaise).toArray(LogNormal[]::new);
        this.pspFee = scenario.psps().stream().mapToLong(Scenario.PspSpec::feePaise).toArray();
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
     * Runs the arrival window, then keeps going for the longest PSP timeout so every first attempt
     * gets its response. Webhooks, retries, checks and timers due after that do not happen. Can be
     * called once. Ground truth becomes readable when it returns.
     */
    public void run() {
        if (ran) {
            throw new IllegalStateException("a world runs once");
        }
        ran = true;
        truth.start();
        scheduleNextArrival();
        long cutoff = scenario.endMillis() + drainMillis;
        simulation.runUntil(cutoff);
        truth.finish();
        int banks = bankIds.size();
        int[] peak = new int[banks];
        long[] calls = new long[banks];
        long[] refused = new long[banks];
        for (int b = 0; b < banks; b++) {
            peak[b] = statusApi.peakCallsPerSecond(b);
            calls[b] = statusApi.calls(b);
            refused[b] = statusApi.refused(b);
        }
        metrics.finish(cutoff, peak, calls, refused);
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

    /** Evaluation metrics of the run (ground truth included): read only after {@link #run()}. */
    public RunMetrics metrics() {
        return metrics;
    }

    /** Simulator ground truth. Reading it before {@link #run()} returns is an R8 violation and yields no data. */
    public GroundTruth groundTruth() {
        return truth.truth();
    }

    /** Payment intents that arrived. */
    public long intents() {
        return intents;
    }

    /** Attempts made, first attempts and cascades. */
    public long attempts() {
        return attempts;
    }

    /** Status-API calls the router made. */
    public long statusChecks() {
        return statusChecks;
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
        intents++;
        int m = methodPick.sample(intentRng);
        long amount = methodAmount[m].sampleLong(intentRng, 100);
        int band = bandOf(amount);
        int bank = bankPick.sample(intentRng);
        long intentId = nextIntentId++;
        ensureIntentCapacity(intentId);
        intentMethod[(int) intentId] = (byte) m;
        intentBand[(int) intentId] = (byte) band;
        intentBank[(int) intentId] = (short) bank;
        intentAmount[(int) intentId] = amount;
        truth.countIntent(m, band, bank);
        metrics.intentArrived(intentId, simulation.now(), m, bank);
        startAttempt(intentId);
        scheduleNextArrival();
    }

    private void startAttempt(long intentId) {
        long now = simulation.now();
        int i = (int) intentId;
        int m = intentMethod[i];
        int band = intentBand[i];
        int bank = intentBank[i];
        long amount = intentAmount[i];
        int hour = calendar.hourOfDay(now);
        boolean peak = calendar.isPeak(now);
        int attemptNumber = ++intentAttempts[i];
        PaymentContext context = new PaymentContext(intentId, methods[m], amount, band, bankIds.get(bank), hour);

        Decision decision = router.route(context, now);
        int psp = pspIndex(decision.chosenPsp());
        Attempt a = new Attempt(nextAttemptId++, intentId, attemptNumber, psp, bank, methods[m], band, amount, now);
        attempts++;
        metrics.attemptStarted(attemptNumber, pspFee[psp]);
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
        if (a.trueOutcome instanceof Outcome.Success) {
            metrics.intentSucceeds(intentId, amount);
        }
        hasher.recordDecision(now, a, decision);
        audit.attemptStarted(now, a.id, intentId, attemptNumber, psp, bank, decision, a.trueOutcome);
        stats.recordAttempt(a, m, hour, peak);
        simulation.schedule(a.respondAt, () -> onResponse(a));
    }

    private void onResponse(Attempt a) {
        hasher.recordResponse(a);
        if (a.isIndeterminate()) {
            statusApi.register(a);
            metrics.attemptIndeterminate(a.id, a.createdAt);
            if (a.webhookAt != Attempt.NO_WEBHOOK) {
                simulation.schedule(a.webhookAt, () -> onWebhook(a));
            }
        } else {
            audit.outcomeKnown(a.respondAt, a.id, a.response);
        }
        deliver(observation(a, Observation.Source.RESPONSE, a.respondAt, a.response, null));
    }

    private void onWebhook(Attempt a) {
        hasher.recordWebhook(a);
        stats.recordWebhookDelivered();
        audit.outcomeKnown(a.webhookAt, a.id, a.trueOutcome);
        metrics.finalOutcomeLearned(a.id, a.webhookAt);
        deliver(observation(a, Observation.Source.WEBHOOK, a.webhookAt, a.trueOutcome, null));
    }

    private void onStatusCheck(long attemptId, boolean customerInitiated) {
        long now = simulation.now();
        Attempt a = statusApi.attempt(attemptId);
        statusChecks++;
        metrics.statusCheck();
        audit.statusCheck(now, attemptId, customerInitiated);
        StatusCheckResult result = statusApi.check(attemptId);
        hasher.recordCheck(now, attemptId, customerInitiated, result);
        Outcome seen = Outcome.PENDING;
        if (result instanceof StatusCheckResult.Resolved r) {
            seen = r.outcome();
            audit.outcomeKnown(now, attemptId, seen);
            metrics.finalOutcomeLearned(attemptId, now);
        }
        deliver(observation(a, Observation.Source.STATUS_CHECK, now, seen, result));
    }

    private void deliver(Observation o) {
        listener.onObservation(o);
        router.onObservation(o, actions);
    }

    private Observation observation(Attempt a, Observation.Source source, long time, Outcome outcome,
            StatusCheckResult checkResult) {
        return new Observation(time, source, a.id, a.intentId, a.attemptNumber, pspIds.get(a.psp),
                bankIds.get(a.bank), a.method, outcome, checkResult);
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
            throw new IllegalStateException("router chose unknown PSP " + id);
        }
        return index;
    }

    private void ensureIntentCapacity(long id) {
        if (id >= intentMethod.length) {
            int size = (int) Math.min(Integer.MAX_VALUE - 8, Math.max(id + 1, 2L * intentMethod.length));
            intentMethod = Arrays.copyOf(intentMethod, size);
            intentBand = Arrays.copyOf(intentBand, size);
            intentBank = Arrays.copyOf(intentBank, size);
            intentAmount = Arrays.copyOf(intentAmount, size);
            intentAttempts = Arrays.copyOf(intentAttempts, size);
        }
    }

    /** The router's handle on the world. */
    private final class Actions implements RouterActions {

        @Override
        public long now() {
            return simulation.now();
        }

        @Override
        public void retry(long intentId) {
            if (intentId <= 0 || intentId >= nextIntentId) {
                throw new IllegalArgumentException("no intent with id " + intentId);
            }
            simulation.schedule(simulation.now(), () -> startAttempt(intentId));
        }

        @Override
        public void statusCheck(long attemptId, boolean customerInitiated) {
            statusApi.attempt(attemptId); // fail fast on an unknown attempt
            simulation.schedule(simulation.now(), () -> onStatusCheck(attemptId, customerInitiated));
        }

        @Override
        public void at(long timeMillis, Consumer<RouterActions> action) {
            Objects.requireNonNull(action, "action");
            simulation.schedule(timeMillis, () -> action.accept(this));
        }
    }
}
