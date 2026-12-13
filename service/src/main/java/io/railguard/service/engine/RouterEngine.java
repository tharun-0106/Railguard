package io.railguard.service.engine;

import io.railguard.core.cascade.AttemptKey;
import io.railguard.core.cascade.CascadeRules;
import io.railguard.core.cascade.IntentCascade;
import io.railguard.core.health.CusumDetector;
import io.railguard.core.health.HealthState;
import io.railguard.core.health.HealthTransition;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.posterior.FractionalImputation;
import io.railguard.core.posterior.ResolutionSurvival;
import io.railguard.core.resolution.BudgetedResolver;
import io.railguard.core.resolution.CheckAllocator;
import io.railguard.core.resolution.CheckCandidate;
import io.railguard.core.resolution.PendingAttempt;
import io.railguard.core.resolution.PendingResolver;
import io.railguard.core.resolution.ScheduleResolver;
import io.railguard.core.resolution.VoiAllocator;
import io.railguard.core.routing.CheckCostEstimator;
import io.railguard.core.routing.Decision;
import io.railguard.core.routing.EliminatingPolicy;
import io.railguard.core.routing.ObservedOutcome;
import io.railguard.core.routing.PendingAwarePosterior;
import io.railguard.core.routing.RoutingPolicy;
import io.railguard.core.routing.ThompsonSampling;
import io.railguard.core.status.PeakHours;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.core.status.StatusCheckGate.CheckRequest;
import io.railguard.core.status.StatusCheckGate.Deferred;
import io.railguard.core.status.StatusCheckLimits;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.core.time.Clock;
import io.railguard.core.time.Scheduler;
import io.railguard.service.config.RailguardProperties;
import io.railguard.service.metrics.RouterMetrics;
import io.railguard.service.status.GateStatusClient;
import io.railguard.service.status.PspStatusClient;
import io.railguard.service.store.RouterStore;
import io.railguard.service.store.Rows.Attempt;
import io.railguard.service.store.Rows.DecisionRow;
import io.railguard.service.store.Rows.Intent;
import io.railguard.service.store.Rows.RebuildData;
import io.railguard.service.store.Rows.StatusCheck;
import io.railguard.service.store.Rows.Webhook;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The live router (DESIGN §12): the router-core components the simulator runs, wired the same way
 * ({@code Policies.factory}, {@code CoreSimRouter}), behind a REST API and backed by Postgres.
 *
 * <p><b>Threads and time.</b> Router-core classes are not thread-safe, so every operation runs under
 * one lock. Router time never goes backwards: each operation runs at {@code max(last time, clock)}.
 * Tasks the resolvers schedule (allocator ticks, scheduled checks) go into the router's own queue; before
 * any operation, every due task runs in time order at its own time, as the simulator's event loop
 * would, and a {@link Waker} makes sure due tasks run even without requests.
 *
 * <p><b>Observations.</b> Each attempt's PSP response is delivered to the policy (and the outage
 * detector, unless elimination feeds it); an indeterminate response goes to the resolver. Its first
 * final outcome, by webhook or status check, is delivered once, then the resolver hears of it. Every
 * observation and every status check sent gets the next sequence number, stored with it.
 *
 * <p><b>Cascade</b> (DESIGN §8.6). Each intent runs an {@link IntentCascade}: a new attempt is refused
 * unless the intent is new or the previous attempt was a technical decline the rules let cascade.
 *
 * <p><b>Rebuild.</b> At startup the router replays, in sequence order, every observation and status
 * check of the last {@code rebuild-window} plus everything about open intents and open attempts, into
 * fresh components: the policy and detector learn the same observations, the allocator's survival
 * estimator the same openings and resolutions, the gate the same checks (with its client muted), and the
 * resolver gets back its open attempts with their check history.
 */
public final class RouterEngine implements GateStatusClient.Host {

    private static final Logger log = LoggerFactory.getLogger(RouterEngine.class);

    // ------------------------------------------------------------------ API types

    public record RouteCommand(long intentId, PaymentMethod method, long amountPaise, String bank) {}

    public record RouteResult(long intentId, int attemptNumber, String attemptKey, Decision decision) {}

    public record ResponseCommand(String attemptKey, Outcomes.Kind outcome, String declineCode, long latencyMs) {}

    /**
     * @param next          what the intent does next: {@code CASCADE}, {@code AWAIT_RESOLUTION} or {@code STOP}
     * @param stopReason    why it stopped, when {@code next} is {@code STOP}
     * @param cascadeTo     PSPs the next attempt may use, when {@code next} is {@code CASCADE}
     */
    public record ResponseResult(String attemptKey, long intentId, String intentState, String next, String stopReason,
            List<String> cascadeTo) {}

    public record WebhookCommand(String psp, String eventId, String attemptKey, Outcomes.Kind outcome,
            String declineCode) {}

    /** @param applied whether the webhook told the router the attempt's final outcome now */
    public record WebhookResult(boolean duplicate, boolean applied) {}

    public record KeyHealth(String bank, HealthState state, double suspicion) {}

    /** @param banks the effective state per payer bank: the worse of the PSP and (PSP, bank) keys */
    public record PspHealth(String psp, HealthState state, double suspicion, List<KeyHealth> banks) {}

    /**
     * One open indeterminate attempt in the check queue.
     *
     * @param gate          {@code ALLOWED} if the gate would let a check through now, else {@code DEFERRED}
     * @param deferredBy    the rules that would refuse it
     * @param notBefore     when those rules would allow it, absent other traffic; null if allowed
     * @param score         the allocator's score; null when the gate would refuse it or there is no allocator
     */
    public record QueueEntry(String attemptKey, long intentId, String psp, String bank, String kind, long createdAt,
            long respondedAt, int checksSent, int checksInWindow, String gate, List<String> deferredBy, Long notBefore,
            Double score) {}

    /** What a restart must rebuild, for tests. */
    public record Snapshot(Map<String, List<Double>> posterior, Map<String, String> health,
            Map<String, Double> suspicion, Map<String, String> openAttempts, Map<Long, String> intents,
            long creditMicros, long nextSeq, long nextAttemptId) {}

    // ------------------------------------------------------------------ components

    private final RouterStore store;
    private final Clock clock;
    private final Waker waker;
    private final RouterMetrics metrics;
    private final long seed;
    private final List<String> psps;
    private final List<String> banks;
    private final Set<String> pspSet;
    private final Set<String> bankSet;
    private final long[] amountBands;
    private final long offsetMillis;
    private final CascadeRules cascadeRules;
    private final long rebuildWindowMillis;
    private final long microCreditsPerIntent;

    private final ThompsonSampling ts;
    private final RoutingPolicy policy;
    private final CusumDetector detector;
    private final boolean eliminate;
    private final CheckCostEstimator costs; // null: no feedback-cost term
    private final GateStatusClient gateClient;
    private final StatusCheckGate gate;
    private final PendingResolver resolver;
    private final BudgetedResolver budgeted; // null for the schedule resolver
    private final CheckAllocator allocator; // null for the schedule resolver

    // ------------------------------------------------------------------ state (guarded by lock)

    private static final class LiveIntent {
        final Intent row;
        final IntentCascade cascade;

        LiveIntent(Intent row, IntentCascade cascade) {
            this.row = row;
            this.cascade = cascade;
        }
    }

    /** An attempt whose final outcome the router has not learned: in flight or indeterminate. */
    private static final class LiveAttempt {
        final long attemptId;
        final long intentId;
        final String key;
        final String psp;
        final String bank;
        final PaymentMethod method;
        final long createdAt;
        Outcome response; // null while in flight
        PendingAttempt pending; // set once the response is indeterminate
        int checksSent;
        long lastCheckAt = CheckCandidate.NEVER;

        LiveAttempt(long attemptId, long intentId, String key, String psp, String bank, PaymentMethod method,
                long createdAt) {
            this.attemptId = attemptId;
            this.intentId = intentId;
            this.key = key;
            this.psp = psp;
            this.bank = bank;
            this.method = method;
            this.createdAt = createdAt;
        }
    }

    private record Task(long time, long order, Runnable run) {}

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<Long, LiveIntent> intents = new HashMap<>(); // lookup only
    private final Map<Long, LiveAttempt> attempts = new HashMap<>(); // lookup only
    private final Map<String, Long> attemptIds = new HashMap<>(); // lookup only
    private final PriorityQueue<Task> tasks = new PriorityQueue<>(
            Comparator.comparingLong(Task::time).thenComparingLong(Task::order));
    private long taskOrder;
    private int indeterminate;
    private long seq = 1;
    private long nextAttemptId = 1;
    private long now = Long.MIN_VALUE;
    private boolean replaying;

    public RouterEngine(RailguardProperties props, RouterStore store, Clock clock, Waker waker,
            Executor statusCheckExecutor, PspStatusClient statusTransport, RouterMetrics metrics, long seed) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.waker = Objects.requireNonNull(waker, "waker");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.seed = seed;
        psps = props.psps().stream().map(RailguardProperties.Psp::id).toList();
        banks = props.banks().stream().map(RailguardProperties.Bank::id).toList();
        pspSet = Set.copyOf(psps);
        bankSet = Set.copyOf(banks);
        amountBands = props.amountBands().stream().mapToLong(Long::longValue).toArray();
        for (int i = 1; i < amountBands.length; i++) {
            if (amountBands[i] <= amountBands[i - 1]) {
                throw new IllegalArgumentException("railguard.amount-bands must increase: " + props.amountBands());
            }
        }
        offsetMillis = ZoneOffset.of(props.zoneOffset()).getTotalSeconds() * 1000L;
        cascadeRules = new CascadeRules(props.cascade().maxAttempts(), props.cascade().userBudget().toMillis());
        rebuildWindowMillis = props.rebuildWindow().toMillis();
        if (rebuildWindowMillis <= 0) {
            throw new IllegalArgumentException("railguard.rebuild-window must be positive");
        }

        RailguardProperties.Limits l = props.limits();
        StatusCheckLimits limits = new StatusCheckLimits(l.minDelay().toMillis(), l.maxChecksPerAttempt(),
                l.window().toMillis(), l.tokenRateFraction(), l.burstSeconds(), l.peakNonCustomerFraction());
        List<StatusCheckGate.Bank> gateBanks = props.banks().stream()
                .map(b -> new StatusCheckGate.Bank(b.id(), b.statusApiCapacityPerSecond())).toList();
        PeakHours peakHours = new PeakHours((int) (offsetMillis / 1000), props.peakWindows().stream()
                .map(RouterEngine::window).toList());

        // routing (as Policies.routing)
        RailguardProperties.Routing r = props.routing();
        double kappa = r.kappa();
        costs = kappa > 0 ? new CheckCostEstimator(psps, banks, CheckCostEstimator.Config.defaults()) : null;
        ThompsonSampling.Config tsConfig = ThompsonSampling.Config.defaults();
        PendingAwarePosterior pending = switch (r.policy()) {
            case ThompsonSampling.NAME -> null;
            case "ts-pa" -> new FractionalImputation(psps, banks, tsConfig.halfLifeMillis(),
                    FractionalImputation.Config.defaults());
            default -> throw new IllegalArgumentException("railguard.routing.policy must be ts or ts-pa, was "
                    + r.policy());
        };
        String name = kappa > 0 ? r.policy() + "-k" + BigDecimal.valueOf(kappa).stripTrailingZeros().toPlainString()
                : r.policy();
        ts = new ThompsonSampling(psps, banks, tsConfig, name, pending, costs, kappa, rng("router/ts/decision"),
                rng("router/ts/explore"), rng("router/ts/propensity"));
        RailguardProperties.Detector d = props.detector();
        detector = new CusumDetector(psps, banks, new CusumDetector.Config(d.shift(), d.alarmThreshold(),
                d.downThreshold(), d.recoveryThreshold(), d.cooldown().toMillis(), d.referenceHalfLife().toMillis(),
                d.priorRate(), d.priorWeight(), d.minRate()), this::onHealth);
        eliminate = r.eliminate();
        policy = eliminate ? new EliminatingPolicy(ts, detector, psps, d.probeShare(), rng("router/probe")) : ts;

        // resolution (as Policies.factory): the gate is the only way to a status API
        gateClient = new GateStatusClient(this, statusTransport, statusCheckExecutor);
        gate = new StatusCheckGate(limits, gateBanks, peakHours, gateClient, StatusCheckGate.Mode.ENFORCE);
        Scheduler scheduler = this::schedule;
        RailguardProperties.Resolver res = props.resolver();
        switch (res.type()) {
            case VoiAllocator.NAME, VoiAllocator.URGENCY_ONLY_NAME -> {
                VoiAllocator.Config config = res.type().equals(VoiAllocator.NAME) ? VoiAllocator.Config.defaults()
                        : VoiAllocator.Config.urgencyOnly();
                allocator = new VoiAllocator(config, ts, detector, banks, ResolutionSurvival.Config.defaults(),
                        limits.maxChecksPerAttempt(), rng("router/voi/relevance"));
                microCreditsPerIntent = BudgetedResolver.microCreditsPerIntent(res.checksPerIntent(), 1);
                budgeted = new BudgetedResolver(gate, scheduler, allocator, microCreditsPerIntent,
                        res.tick().toMillis());
                resolver = budgeted;
            }
            case ScheduleResolver.NAME -> {
                allocator = null;
                budgeted = null;
                microCreditsPerIntent = 0;
                resolver = new ScheduleResolver(gate, scheduler, rng("router/schedule/jitter"),
                        ScheduleResolver.Schedule.defaults());
            }
            default -> throw new IllegalArgumentException("railguard.resolver.type must be voi, voi-u or schedule, was "
                    + res.type());
        }
    }

    public String policyName() {
        return policy.name();
    }

    public String resolverName() {
        return resolver.name();
    }

    public long seed() {
        return seed;
    }

    public List<String> psps() {
        return psps;
    }

    public List<String> banks() {
        return banks;
    }

    // ------------------------------------------------------------------ operations

    /** Routes a new intent, or the next attempt of a cascading one. */
    public RouteResult route(RouteCommand c) {
        Objects.requireNonNull(c.method(), "method");
        if (!bankSet.contains(c.bank())) {
            throw new InvalidRequestException("unknown bank " + c.bank() + "; known: " + banks);
        }
        return locked(() -> {
            long t = now;
            LiveIntent li = intents.get(c.intentId());
            if (li == null) {
                Intent row = new Intent(c.intentId(), c.method(), c.amountPaise(), band(c.amountPaise()), c.bank(),
                        IntentCascade.State.CREATED.name(), t);
                if (!store.insertIntent(row)) {
                    String state = store.intent(c.intentId()).map(Intent::state).orElse("unknown");
                    throw new ConflictException("intent " + c.intentId() + " has ended (" + state
                            + "); a new payment needs a new intent id");
                }
                li = new LiveIntent(row, new IntentCascade(c.intentId(), psps, cascadeRules));
                intents.put(c.intentId(), li);
            } else if (li.row.method() != c.method() || li.row.amountPaise() != c.amountPaise()
                    || !li.row.bank().equals(c.bank())) {
                throw new ConflictException("intent " + c.intentId() + " was routed with a different method, amount "
                        + "or bank");
            }
            IntentCascade cascade = li.cascade;
            IntentCascade.State state = cascade.state();
            if (state != IntentCascade.State.CREATED && state != IntentCascade.State.CASCADING) {
                throw new ConflictException("intent " + c.intentId() + " is " + state + ": a new attempt needs a "
                        + "technical decline that may cascade");
            }
            boolean first = state == IntentCascade.State.CREATED;
            PaymentContext context = new PaymentContext(c.intentId(), li.row.method(), li.row.amountPaise(),
                    li.row.amountBand(), li.row.bank(), hourOfDay(t));
            Decision decision;
            if (first) {
                resolver.onRouted(t);
                decision = policy.route(context, t);
            } else {
                decision = policy.route(context, t, cascade.eligible());
            }
            requireValid(decision);
            AttemptKey key = cascade.begin(decision.chosenPsp(), t);
            long attemptId = nextAttemptId++;
            store.insertAttempt(Attempt.routed(attemptId, c.intentId(), key.attemptNumber(), key.value(),
                    decision.chosenPsp(), li.row.bank(), li.row.method(), t), new DecisionRow(attemptId, decision, t));
            store.updateIntentState(c.intentId(), cascade.state().name(), t);
            LiveAttempt a = new LiveAttempt(attemptId, c.intentId(), key.value(), decision.chosenPsp(), li.row.bank(),
                    li.row.method(), t);
            attempts.put(attemptId, a);
            attemptIds.put(a.key, attemptId);
            metrics.decision(decision.policy(), decision.chosenPsp(), first);
            log.atDebug().addKeyValue("intentId", c.intentId()).addKeyValue("psp", decision.chosenPsp())
                    .addKeyValue("bank", li.row.bank()).addKeyValue("policy", decision.policy())
                    .addKeyValue("propensity", decision.propensity()).addKeyValue("decision", key.value())
                    .log("routed");
            return new RouteResult(c.intentId(), key.attemptNumber(), key.value(), decision);
        });
    }

    /** The PSP's synchronous answer to an attempt: final, pending or timeout. */
    public ResponseResult respond(ResponseCommand c) {
        if (c.latencyMs() < 0) {
            throw new InvalidRequestException("latencyMs must not be negative");
        }
        return locked(() -> {
            long t = now;
            LiveAttempt a = live(c.attemptKey());
            if (a == null || a.response != null) {
                return repeatedResponse(c, a);
            }
            Outcome outcome = Outcomes.parse(c.outcome(), c.declineCode(), a.method);
            store.recordResponse(a.attemptId, Outcomes.store(outcome), t, c.latencyMs(), seq++);
            a.response = outcome;
            deliver(observed(t, ObservedOutcome.Source.RESPONSE, a, outcome));
            if (outcome.isFinal()) {
                forgetAttempt(a);
                metrics.finalOutcome(a.psp, outcome.kind());
            } else {
                a.pending = new PendingAttempt(a.attemptId, a.intentId, a.psp, a.bank, a.method,
                        ResolutionSurvival.Kind.of(outcome), a.createdAt, t);
                indeterminate++;
                resolver.onIndeterminate(a.pending, t);
            }
            LiveIntent li = intents.get(a.intentId);
            IntentCascade.Next next = li.cascade.onResponse(outcome, t);
            saveIntentState(li, t);
            if (!outcome.isFinal()) {
                applyEarlyWebhook(a, t);
            }
            return result(a.key, a.intentId, li.cascade.state().name(), next);
        });
    }

    /** A PSP webhook with an attempt's final outcome; deduplicated on (PSP, event id). */
    public WebhookResult webhook(WebhookCommand c) {
        if (!pspSet.contains(c.psp())) {
            throw new NotFoundException("unknown PSP " + c.psp());
        }
        return locked(() -> {
            long t = now;
            LiveAttempt a = live(c.attemptKey());
            Attempt row = a != null ? null
                    : store.attemptByKey(c.attemptKey())
                            .orElseThrow(() -> new NotFoundException("unknown attempt " + c.attemptKey()));
            String psp = a != null ? a.psp : row.psp();
            if (!psp.equals(c.psp())) {
                throw new ConflictException("attempt " + c.attemptKey() + " went to " + psp + ", not " + c.psp());
            }
            Outcome outcome = Outcomes.parse(c.outcome(), c.declineCode(), a != null ? a.method : row.method());
            if (!outcome.isFinal()) {
                throw new InvalidRequestException("a webhook reports a final outcome, not " + c.outcome());
            }
            boolean applies = a != null && a.pending != null;
            long attemptId = a != null ? a.attemptId : row.attemptId();
            if (!store.insertWebhook(new Webhook(c.psp(), c.eventId(), attemptId, Outcomes.store(outcome), t,
                    applies))) {
                return new WebhookResult(true, false);
            }
            if (applies) {
                learnFinal(a, outcome, ObservedOutcome.Source.WEBHOOK, t);
            }
            return new WebhookResult(false, applies);
        });
    }

    /** Health per PSP and per (PSP, payer bank), from the outage detector. */
    public List<PspHealth> health() {
        return locked(() -> {
            List<PspHealth> out = new ArrayList<>();
            for (String p : psps) {
                List<KeyHealth> perBank = new ArrayList<>();
                for (String b : banks) {
                    perBank.add(new KeyHealth(b, detector.state(p, b), detector.suspicion(p, b)));
                }
                out.add(new PspHealth(p, detector.pspState(p), detector.suspicion(p, null), perBank));
            }
            return out;
        });
    }

    /** Open indeterminate attempts with their gate status and allocator scores, highest score first. */
    public List<QueueEntry> checkQueue() {
        return locked(() -> {
            long t = now;
            int cap = gate.limits().maxChecksPerAttempt();
            List<LiveAttempt> open = attempts.values().stream().filter(a -> a.pending != null)
                    .sorted(Comparator.comparingLong(a -> a.attemptId)).toList();
            List<CheckCandidate> candidates = new ArrayList<>();
            List<Integer> candidateIndex = new ArrayList<>();
            List<StatusCheckGate.Result> previews = new ArrayList<>();
            for (int i = 0; i < open.size(); i++) {
                LiveAttempt a = open.get(i);
                StatusCheckGate.Result preview = gate.preview(request(a, false), t);
                previews.add(preview);
                if (!(preview instanceof Deferred)) {
                    candidates.add(new CheckCandidate(a.pending, a.checksSent, a.lastCheckAt,
                            cap - gate.checksInWindow(a.attemptId, t)));
                    candidateIndex.add(i);
                }
            }
            Double[] scores = new Double[open.size()];
            if (allocator != null && !candidates.isEmpty()) {
                double[] s = new double[candidates.size()];
                allocator.score(candidates, t, s);
                for (int j = 0; j < s.length; j++) {
                    scores[candidateIndex.get(j)] = s[j];
                }
            }
            List<QueueEntry> out = new ArrayList<>();
            for (int i = 0; i < open.size(); i++) {
                LiveAttempt a = open.get(i);
                Deferred deferred = previews.get(i) instanceof Deferred d ? d : null;
                out.add(new QueueEntry(a.key, a.intentId, a.psp, a.bank, a.pending.kind().name(), a.createdAt,
                        a.pending.respondedAt(), a.checksSent, gate.checksInWindow(a.attemptId, t),
                        deferred == null ? "ALLOWED" : "DEFERRED",
                        deferred == null ? List.of() : deferred.rules().stream().map(Enum::name).sorted().toList(),
                        deferred == null ? null : deferred.notBefore(), scores[i]));
            }
            out.sort(Comparator.comparing((QueueEntry e) -> e.score() == null ? Double.NEGATIVE_INFINITY : e.score())
                    .reversed().thenComparing(QueueEntry::attemptKey));
            return out;
        });
    }

    /** Runs every task due by now. */
    public void runDue() {
        locked(() -> null);
    }

    /** The state a restart must rebuild, at router time now. */
    public Snapshot snapshot() {
        return locked(() -> {
            long t = now;
            Map<String, List<Double>> posterior = new TreeMap<>();
            double[] alpha = new double[psps.size()];
            double[] beta = new double[psps.size()];
            for (PaymentMethod m : PaymentMethod.values()) {
                for (String b : banks) {
                    ts.posterior(m, b, t, alpha, beta);
                    List<Double> ab = new ArrayList<>();
                    for (int p = 0; p < psps.size(); p++) {
                        ab.add(alpha[p]);
                        ab.add(beta[p]);
                    }
                    posterior.put(m + "|" + b, ab);
                }
            }
            Map<String, String> health = new TreeMap<>();
            Map<String, Double> suspicion = new TreeMap<>();
            for (String p : psps) {
                health.put(p, detector.pspState(p).name());
                suspicion.put(p, detector.suspicion(p, null));
                for (String b : banks) {
                    health.put(p + "|" + b, detector.state(p, b).name());
                    suspicion.put(p + "|" + b, detector.suspicion(p, b));
                }
            }
            Map<String, String> open = new TreeMap<>();
            for (LiveAttempt a : attempts.values()) {
                open.put(a.key, (a.pending == null ? "IN_FLIGHT" : a.pending.kind().name()) + " sent=" + a.checksSent
                        + " last=" + a.lastCheckAt + " window=" + gate.checksInWindow(a.attemptId, t));
            }
            Map<Long, String> live = new TreeMap<>();
            for (LiveIntent li : intents.values()) {
                live.put(li.row.intentId(), li.cascade.state() + " " + li.cascade.tried());
            }
            return new Snapshot(posterior, health, suspicion, open, live,
                    budgeted == null ? -1 : budgeted.creditMicros(), seq, nextAttemptId);
        });
    }

    // ------------------------------------------------------------------ gate client host

    @Override
    public GateStatusClient.Sent recordCheck(long attemptId, boolean customerInitiated) {
        LiveAttempt a = attempts.get(attemptId);
        if (a == null || a.pending == null) {
            throw new IllegalStateException("gate checked attempt " + attemptId + ", which is not open");
        }
        long id = seq++;
        store.insertStatusCheck(new StatusCheck(id, attemptId, a.psp, a.bank, customerInitiated, now, null, null,
                null));
        a.checksSent++;
        a.lastCheckAt = now;
        if (costs != null) {
            costs.checkSent(a.psp, now);
        }
        metrics.checkSent(a.bank);
        return new GateStatusClient.Sent(id, a.psp, a.key);
    }

    @Override
    public void answered(long checkId, long attemptId, StatusCheckResult result) {
        locked(() -> {
            long t = now;
            String kind;
            String code = null;
            switch (result) {
                case StatusCheckResult.Resolved r -> {
                    kind = r.outcome().kind();
                    code = Outcomes.store(r.outcome()).code();
                }
                case StatusCheckResult.StillPending p -> kind = "STILL_PENDING";
                case StatusCheckResult.Unavailable u -> kind = "UNAVAILABLE";
            }
            store.recordStatusCheckResult(checkId, kind, code, t);
            metrics.checkAnswered(result instanceof StatusCheckResult.Resolved ? "resolved" : kind);
            LiveAttempt a = attempts.get(attemptId);
            if (result instanceof StatusCheckResult.Resolved r && a != null && a.pending != null) {
                learnFinal(a, r.outcome(), ObservedOutcome.Source.STATUS_CHECK, t);
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ rebuild

    /** Rebuilds the router's state from the store. Call once, before serving. */
    public void rebuild() {
        lock.lock();
        try {
            if (now != Long.MIN_VALUE) {
                throw new IllegalStateException("rebuild runs once, before any operation");
            }
            long since = clock.nowMillis() - rebuildWindowMillis;
            RebuildData data = store.loadRebuild(since);
            seq = data.maxSeq() + 1;
            nextAttemptId = data.maxAttemptId() + 1;
            now = Math.max(clock.nowMillis(), data.maxTime());
            replaying = true;
            gateClient.muted(true);
            try {
                replay(data);
            } finally {
                gateClient.muted(false);
                replaying = false;
            }
            afterOperation();
            log.atInfo().addKeyValue("openIntents", intents.size()).addKeyValue("openAttempts", attempts.size())
                    .addKeyValue("attemptsReplayed", data.attempts().size())
                    .addKeyValue("checksReplayed", data.checks().size()).addKeyValue("policy", policy.name())
                    .addKeyValue("resolver", resolver.name()).addKeyValue("seed", seed)
                    .log("router state rebuilt");
        } finally {
            lock.unlock();
        }
        drainAndWake();
    }

    private void replay(RebuildData data) {
        Map<Long, Attempt> byId = new HashMap<>(); // lookup only
        Map<Long, List<Attempt>> byIntent = new HashMap<>(); // lookup only
        for (Attempt a : data.attempts()) {
            byId.put(a.attemptId(), a);
            byIntent.computeIfAbsent(a.intentId(), k -> new ArrayList<>()).add(a);
        }
        // cascades of open intents, and their open attempts
        for (Intent i : data.openIntents()) {
            IntentCascade cascade = new IntentCascade(i.intentId(), psps, cascadeRules);
            List<Attempt> own = new ArrayList<>(byIntent.getOrDefault(i.intentId(), List.of()));
            own.sort(Comparator.comparingInt(Attempt::attemptNumber));
            for (Attempt a : own) {
                cascade.begin(a.psp(), a.createdAt());
                if (a.response() != null) {
                    cascade.onResponse(Outcomes.load(a.response()), a.respondedAt());
                }
                if (a.finalOutcome() != null && cascade.state() == IntentCascade.State.INDETERMINATE) {
                    cascade.onResolved(Outcomes.load(a.finalOutcome()));
                }
                boolean open = a.finalOutcome() == null
                        && (a.response() == null || !Outcomes.load(a.response()).isFinal());
                if (open) {
                    LiveAttempt live = new LiveAttempt(a.attemptId(), a.intentId(), a.attemptKey(), a.psp(), a.bank(),
                            a.method(), a.createdAt());
                    if (a.response() != null) {
                        live.response = Outcomes.load(a.response());
                        live.pending = pending(a);
                        indeterminate++;
                    }
                    attempts.put(a.attemptId(), live);
                    attemptIds.put(live.key, a.attemptId());
                }
            }
            if (!cascade.isTerminal()) {
                intents.put(i.intentId(), new LiveIntent(i, cascade));
            }
        }
        for (StatusCheck c : data.checks()) {
            LiveAttempt a = attempts.get(c.attemptId());
            if (a != null) {
                a.checksSent++;
                a.lastCheckAt = Math.max(a.lastCheckAt, c.sentAt());
            }
        }
        // observations and checks, in the order the router saw them
        record Event(long seq, Attempt attempt, boolean isFinal, StatusCheck check) {}
        List<Event> events = new ArrayList<>();
        for (Attempt a : data.attempts()) {
            if (a.responseSeq() != null) {
                events.add(new Event(a.responseSeq(), a, false, null));
            }
            if (a.finalSeq() != null) {
                events.add(new Event(a.finalSeq(), a, true, null));
            }
        }
        for (StatusCheck c : data.checks()) {
            events.add(new Event(c.checkId(), null, false, c));
        }
        events.sort(Comparator.comparingLong(Event::seq));
        for (Event e : events) {
            if (e.check() != null) {
                StatusCheck c = e.check();
                Attempt a = byId.get(c.attemptId());
                if (a == null) {
                    continue;
                }
                if (costs != null) {
                    costs.checkSent(c.psp(), c.sentAt());
                }
                gate.request(new CheckRequest(c.attemptId(), c.bank(), a.createdAt(), c.customerInitiated()),
                        c.sentAt());
            } else if (!e.isFinal()) {
                Attempt a = e.attempt();
                Outcome response = Outcomes.load(a.response());
                deliver(new ObservedOutcome(a.respondedAt(), ObservedOutcome.Source.RESPONSE, a.attemptId(),
                        a.intentId(), a.psp(), a.bank(), a.method(), response));
                if (!response.isFinal() && allocator != null) {
                    allocator.opened(pending(a), a.respondedAt());
                }
            } else {
                Attempt a = e.attempt();
                Outcome outcome = Outcomes.load(a.finalOutcome());
                deliver(new ObservedOutcome(a.finalAt(), a.finalSource(), a.attemptId(), a.intentId(), a.psp(),
                        a.bank(), a.method(), outcome));
                if (allocator != null) {
                    allocator.resolved(a.attemptId(), outcome, a.finalAt());
                }
                gate.forget(a.attemptId());
            }
        }
        // the resolver takes back the attempts still open
        List<LiveAttempt> open = attempts.values().stream().filter(a -> a.pending != null)
                .sorted(Comparator.comparingLong(a -> a.attemptId)).toList();
        if (budgeted != null) {
            long credit = Math.max(0, data.firstAttemptsInWindow() * microCreditsPerIntent
                    - data.allocatorChecksInWindow() * BudgetedResolver.MICROS_PER_CHECK);
            budgeted.restore(open.stream()
                    .map(a -> new BudgetedResolver.Restored(a.pending, a.checksSent, a.lastCheckAt)).toList(),
                    credit, now);
        } else {
            for (LiveAttempt a : open) {
                resolver.onIndeterminate(a.pending, now);
            }
        }
    }

    private static PendingAttempt pending(Attempt a) {
        return new PendingAttempt(a.attemptId(), a.intentId(), a.psp(), a.bank(), a.method(),
                ResolutionSurvival.Kind.of(Outcomes.load(a.response())), a.createdAt(), a.respondedAt());
    }

    // ------------------------------------------------------------------ internals

    /** Runs {@code op} under the lock at router time now, after every task due by then. */
    private <T> T locked(Supplier<T> op) {
        T result;
        lock.lock();
        try {
            if (now == Long.MIN_VALUE) {
                throw new IllegalStateException("the router has not been rebuilt yet");
            }
            long target = Math.max(now, clock.nowMillis());
            runTasksUntil(target);
            now = target;
            result = op.get();
            runTasksUntil(now); // tasks the operation scheduled for now
            afterOperation();
        } finally {
            lock.unlock();
        }
        return result;
    }

    private void runTasksUntil(long target) {
        while (!tasks.isEmpty() && tasks.peek().time() <= target) {
            Task task = tasks.poll();
            now = Math.max(now, task.time());
            task.run().run();
        }
    }

    /** Scheduler for the resolvers: the router's own queue, woken by the {@link Waker}. */
    private void schedule(long timeMillis, Runnable task) {
        if (timeMillis < now) {
            throw new IllegalArgumentException("task scheduled in the past: " + timeMillis + " < " + now);
        }
        tasks.add(new Task(timeMillis, taskOrder++, task));
        if (!replaying) {
            waker.wakeAt(timeMillis, this::runDue);
        }
    }

    private void drainAndWake() {
        lock.lock();
        try {
            for (Task t : tasks) {
                waker.wakeAt(t.time(), this::runDue);
            }
        } finally {
            lock.unlock();
        }
    }

    private void afterOperation() {
        metrics.openChecks(indeterminate);
        for (StatusCheckGate.Rule rule : StatusCheckGate.Rule.values()) {
            metrics.gateRefusals(rule, gate.deferred(rule));
        }
    }

    private void learnFinal(LiveAttempt a, Outcome outcome, ObservedOutcome.Source source, long t) {
        store.recordFinal(a.attemptId, Outcomes.store(outcome), source, t, seq++);
        deliver(observed(t, source, a, outcome));
        resolver.onResolved(a.attemptId, outcome, t);
        forgetAttempt(a);
        indeterminate--;
        metrics.finalOutcome(a.psp, outcome.kind());
        LiveIntent li = intents.get(a.intentId);
        if (li != null && li.cascade.state() == IntentCascade.State.INDETERMINATE) {
            li.cascade.onResolved(outcome); // always a stop: indeterminate never cascades
            saveIntentState(li, t);
        }
    }

    /** A webhook that arrived before the attempt's indeterminate response. */
    private void applyEarlyWebhook(LiveAttempt a, long t) {
        List<Webhook> early = store.unappliedWebhooks(a.attemptId);
        if (!early.isEmpty()) {
            Webhook w = early.getFirst();
            store.markWebhookApplied(w.psp(), w.eventId());
            learnFinal(a, Outcomes.load(w.outcome()), ObservedOutcome.Source.WEBHOOK, t);
        }
    }

    private void deliver(ObservedOutcome o) {
        policy.observe(o);
        if (!eliminate) {
            detector.observe(o); // the elimination wrapper feeds its detector itself
        }
    }

    private void forgetAttempt(LiveAttempt a) {
        attempts.remove(a.attemptId);
        attemptIds.remove(a.key);
    }

    private void saveIntentState(LiveIntent li, long t) {
        store.updateIntentState(li.row.intentId(), li.cascade.state().name(), t);
        if (li.cascade.isTerminal()) {
            intents.remove(li.row.intentId());
        }
    }

    private LiveAttempt live(String attemptKey) {
        Long id = attemptIds.get(attemptKey);
        return id == null ? null : attempts.get(id);
    }

    /** A response for an attempt that already has one: the same answer is idempotent, another is a conflict. */
    private ResponseResult repeatedResponse(ResponseCommand c, LiveAttempt live) {
        Attempt row = store.attemptByKey(c.attemptKey())
                .orElseThrow(() -> new NotFoundException("unknown attempt " + c.attemptKey()));
        if (row.response() == null) {
            throw new IllegalStateException("attempt " + c.attemptKey() + " is in flight but not open");
        }
        Outcome outcome = Outcomes.parse(c.outcome(), c.declineCode(), row.method());
        if (!Outcomes.store(outcome).equals(row.response())) {
            throw new ConflictException("attempt " + c.attemptKey() + " already responded " + row.response().kind()
                    + (row.response().code() == null ? "" : " " + row.response().code()));
        }
        LiveIntent li = intents.get(row.intentId());
        String state = li != null ? li.cascade.state().name()
                : store.intent(row.intentId()).map(Intent::state).orElseThrow();
        String next = switch (state) {
            case "CASCADING" -> "CASCADE";
            case "INDETERMINATE" -> "AWAIT_RESOLUTION";
            default -> "STOP";
        };
        List<String> cascadeTo = li != null && li.cascade.state() == IntentCascade.State.CASCADING
                ? List.copyOf(li.cascade.eligible()) : List.of();
        return new ResponseResult(c.attemptKey(), row.intentId(), state, next, null, cascadeTo);
    }

    private static ResponseResult result(String key, long intentId, String state, IntentCascade.Next next) {
        return switch (next) {
            case IntentCascade.Cascade c -> new ResponseResult(key, intentId, state, "CASCADE", null,
                    List.copyOf(c.untried()));
            case IntentCascade.AwaitResolution w -> new ResponseResult(key, intentId, state, "AWAIT_RESOLUTION", null,
                    List.of());
            case IntentCascade.Stop s -> new ResponseResult(key, intentId, state, "STOP", s.reason().name(), List.of());
        };
    }

    private static ObservedOutcome observed(long t, ObservedOutcome.Source source, LiveAttempt a, Outcome outcome) {
        return new ObservedOutcome(t, source, a.attemptId, a.intentId, a.psp, a.bank, a.method, outcome);
    }

    private static CheckRequest request(LiveAttempt a, boolean customerInitiated) {
        return new CheckRequest(a.attemptId, a.bank, a.createdAt, customerInitiated);
    }

    /** R7: a decision the router would log must be meaningful, or nothing is sent anywhere. */
    private static void requireValid(Decision d) {
        if (!(d.propensity() > 0 && d.propensity() <= 1) || !d.chosenIsCandidate()
                || d.candidates().stream().anyMatch(c -> !Double.isFinite(c.score()))) {
            throw new IllegalStateException("invalid decision (R7): " + d);
        }
    }

    private int band(long amountPaise) {
        int band = 0;
        while (band < amountBands.length && amountPaise >= amountBands[band]) {
            band++;
        }
        return band;
    }

    private int hourOfDay(long t) {
        return (int) Math.floorMod(Math.floorDiv(t + offsetMillis, 3_600_000L), 24L);
    }

    private void onHealth(HealthTransition t) {
        metrics.health(t.psp(), t.bank(), t.to());
        if (!replaying) {
            log.atInfo().addKeyValue("psp", t.psp()).addKeyValue("bank", t.bank()).addKeyValue("from", t.from())
                    .addKeyValue("to", t.to()).addKeyValue("statistic", t.statistic()).log("health changed");
        }
    }

    /** A random stream per component, derived from (seed, component name). */
    private SplittableRandom rng(String component) {
        long h = 1125899906842597L;
        for (byte b : component.getBytes(StandardCharsets.UTF_8)) {
            h = 31 * h + b;
        }
        return new SplittableRandom(new SplittableRandom(seed ^ h).nextLong());
    }

    private static PeakHours.Window window(String spec) {
        String[] parts = spec.split("-");
        if (parts.length != 2) {
            throw new IllegalArgumentException("peak window must be HH:MM-HH:MM, was " + spec);
        }
        return new PeakHours.Window(minute(parts[0]), minute(parts[1]));
    }

    private static int minute(String hhmm) {
        String[] p = hhmm.trim().split(":");
        return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
    }
}
