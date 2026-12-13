package io.railguard.loadtest;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.asLongAs;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.doIf;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.nothingFor;
import static io.gatling.javaapi.core.CoreDsl.pause;
import static io.gatling.javaapi.core.CoreDsl.rampUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.core.CoreDsl.stopLoadGeneratorIf;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.OpenInjectionStep;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Session;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import io.railguard.core.outcome.Outcome;
import io.railguard.loadtest.LatencyRecorder.Endpoint;
import io.railguard.loadtest.LatencyRecorder.Stats;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Route and outcome traffic against the live router at increasing rates (DESIGN §13 item 6).
 *
 * <p>One virtual user is one payment intent ({@link PaymentMix}): {@code POST /v1/route}, then
 * {@code POST /v1/outcomes} with the PSP's response; a technical decline the router lets cascade routes
 * again; a pending or timed-out attempt gets its final outcome by webhook 2–20 s later. Arrivals follow
 * the {@link LoadProfile} ladder (open model). Each request is timed client-side into a
 * {@link LatencyRecorder}; {@code after()} writes the table to {@code docs/RESULTS.md} and
 * {@code docs/results/live-loadtest.csv}.
 *
 * <p>System properties: {@code managed} (true: reset the {@code loadtest} schema, start the built service
 * jar and stop it afterwards; false: use the service at {@code baseUrl}), {@code baseUrl}, {@code seed}
 * (default 42), {@code levels}, {@code rampSeconds}, {@code holdSeconds}, {@code gapSeconds},
 * {@code report} (default true). Once the gap after a level is over, a saturated level (see
 * {@link LatencyReport}) stops the load generator, so later levels are not run; SLO failures alone do not.
 */
public class RouterSimulation extends Simulation {

    static final String GATLING_VERSION = "3.16.1";
    private static final String CASCADE = "CASCADE";

    private final boolean managed = Boolean.getBoolean("managed");
    private final boolean report = Boolean.parseBoolean(System.getProperty("report", "true"));
    private final long seed = Long.getLong("seed", 42);
    private final Path repoRoot = Path.of(System.getProperty("repoRoot", "..")).toAbsolutePath().normalize();
    private final ManagedService.Target target = ManagedService.Target.fromEnvironment();
    private final String baseUrl = System.getProperty("baseUrl", target.baseUrl());
    private final LoadProfile profile = LoadProfile.fromSystemProperties();
    private final PaymentMix mix = PaymentMix.baseline(repoRoot, seed);
    private final LatencyRecorder recorder = new LatencyRecorder(profile.size());
    private final LatencyReport.Slo slo = LatencyReport.Slo.DEFAULT;

    private final AtomicLong sequence = new AtomicLong();
    private final long intentIdBase = System.currentTimeMillis() * 1_000;
    private final AtomicInteger evaluatedBlocks = new AtomicInteger(1); // blocks whose predecessor was checked
    private final AtomicInteger firstNotRun = new AtomicInteger(Integer.MAX_VALUE);
    private volatile long startNanos;
    private ManagedService service;
    private String postgres = "unknown";

    public RouterSimulation() {
        HttpProtocolBuilder protocol = http.baseUrl(baseUrl)
                .contentTypeHeader("application/json")
                .acceptHeader("application/json")
                .shareConnections()
                .disableWarmUp();

        ChainBuilder attempt = exec(this::drawAttemptStart)
                .exec(http("route").post("/v1/route")
                        .body(StringBody(this::routeBody))
                        .check(status().is(200).saveAs("status"),
                                jsonPath("$.attemptKey").saveAs("attemptKey"),
                                jsonPath("$.psp").saveAs("psp")))
                .exec(s -> recorded(s, Endpoint.ROUTE))
                .doIf(s -> s.getBoolean("ok")).then(
                        exec(this::drawOutcome)
                                .exec(http("outcome").post("/v1/outcomes")
                                        .body(StringBody(this::outcomeBody))
                                        .check(status().is(200).saveAs("status"),
                                                jsonPath("$.next").saveAs("next")))
                                .exec(s -> recorded(s, Endpoint.OUTCOME))
                                .doIf(s -> s.getBoolean("ok") && s.getBoolean("webhook")).then(
                                        pause(s -> Duration.ofMillis(s.getLong("webhookDelay")))
                                                .exec(s -> started(s.remove("status")))
                                                .exec(http("webhook").post(s -> "/v1/webhooks/" + s.getString("psp"))
                                                        .body(StringBody(this::webhookBody))
                                                        .check(status().is(200).saveAs("status")))
                                                .exec(s -> recorded(s, Endpoint.WEBHOOK))));

        ScenarioBuilder payment = scenario("payment")
                .exec(this::newIntent)
                .exec(stopLoadGeneratorIf(s -> "the router saturated; later levels are not run",
                        s -> stopBeforeThisBlock()))
                .exec(asLongAs(s -> CASCADE.equals(s.getString("next")) && s.getInt("attempt") < 3)
                        .on(attempt));

        setUp(payment.injectOpen(injection())).protocols(protocol);
    }

    @Override
    public void before() {
        if (managed) {
            Path jar = Path.of(System.getProperty("serviceJar",
                    repoRoot.resolve("service/target/service-0.1.0-SNAPSHOT.jar").toString()));
            service = new ManagedService(target, jar, repoRoot.resolve("loadtest/target/loadtest-service.log"), seed);
            System.out.println("[loadtest] starting the service on " + baseUrl + " with a fresh '"
                    + ManagedService.SCHEMA + "' schema");
            service.start(Duration.ofSeconds(120));
        }
        postgres = target.postgresVersion();
        System.out.println("[loadtest] ladder " + profile.levels() + " intents/s; warm-up "
                + profile.warmUp().toSeconds() + " s, ramp " + profile.ramp().toSeconds()
                + " s, hold " + profile.hold().toSeconds() + " s, gap " + profile.gap().toSeconds() + " s; target "
                + baseUrl);
        startNanos = System.nanoTime();
    }

    @Override
    public void after() {
        try {
            if (service != null) {
                service.close();
            }
        } finally {
            List<LatencyReport.Level> levels = LatencyReport.levels(profile, recorder, firstNotRun.get());
            for (LatencyReport.Level l : levels) {
                System.out.println("[loadtest] " + summary(l));
            }
            if (report) {
                LatencyReport.Setup setup = new LatencyReport.Setup(
                        managed ? "service started by the test on a fresh `loadtest` schema" : "service at " + baseUrl,
                        seed, LocalDate.now(ZoneOffset.UTC).toString(), GATLING_VERSION, postgres + " (compose)",
                        managed ? String.join(" ", ManagedService.JVM_ARGS) + ", virtual threads, default settings"
                                : "not started by the test",
                        MachineSpecs.collect());
                Path results = repoRoot.resolve("docs/RESULTS.md");
                Path csv = repoRoot.resolve("docs/results/live-loadtest.csv");
                LatencyReport.write(results, csv, LatencyReport.markdown(levels, slo, profile, setup),
                        LatencyReport.csv(levels, slo));
                System.out.println("[loadtest] wrote " + results + " and " + csv);
            }
        }
    }

    // ------------------------------------------------------------------ injection

    private List<OpenInjectionStep> injection() {
        List<OpenInjectionStep> steps = new ArrayList<>();
        if (!profile.warmUp().isZero()) {
            steps.add(constantUsersPerSec(profile.rate(0)).during(profile.warmUp()));
        }
        for (int i = 0; i < profile.size(); i++) {
            int rate = profile.rate(i);
            if (!profile.ramp().isZero()) {
                steps.add(rampUsersPerSec(Math.max(1, rate / 10.0)).to(rate).during(profile.ramp()));
            }
            steps.add(constantUsersPerSec(rate).during(profile.hold()));
            if (!profile.gap().isZero()) {
                steps.add(nothingFor(profile.gap()));
            }
        }
        return steps;
    }

    /**
     * Whether the user starting now should stop the generator: once per block, when the block's first
     * user arrives (after the previous level's gap), the previous level is checked against the SLO.
     */
    private boolean stopBeforeThisBlock() {
        if (firstNotRun.get() != Integer.MAX_VALUE) {
            return true;
        }
        int block = profile.blockAt(elapsedMillis());
        int checked = evaluatedBlocks.get();
        while (checked <= block) {
            if (evaluatedBlocks.compareAndSet(checked, checked + 1)) {
                int previous = checked - 1;
                LatencyReport.Level l = LatencyReport.levels(profile, recorder, Integer.MAX_VALUE).get(previous);
                System.out.println("[loadtest] " + summary(l));
                if (l.saturated(slo)) {
                    firstNotRun.compareAndSet(Integer.MAX_VALUE, previous + 1);
                    return true;
                }
            }
            checked = evaluatedBlocks.get();
        }
        return false;
    }

    // ------------------------------------------------------------------ session steps

    private Session newIntent(Session s) {
        long n = sequence.getAndIncrement();
        PaymentMix.Intent intent = mix.intent(n);
        return s.setAll(Map.of("n", n, "intentId", intentIdBase + n, "method", intent.method().name(), "amount",
                intent.amountPaise(), "bank", intent.bank(), "attempt", 0, "next", CASCADE));
    }

    private Session drawAttemptStart(Session s) {
        return started(s.remove("status").remove("attemptKey").remove("next").set("attempt", s.getInt("attempt") + 1));
    }

    private Session drawOutcome(Session s) {
        long n = s.getLong("n");
        PaymentMix.Intent intent = mix.intent(n);
        PaymentMix.Attempt a = mix.attempt(n, s.getInt("attempt"), intent, s.getString("psp"));
        Session out = s.setAll(Map.of("response", a.response().kind(), "responseCode", code(a.response()),
                "latencyMs", a.latencyMs(), "webhook", a.needsWebhook(), "webhookDelay", a.webhookDelayMs()));
        if (a.needsWebhook()) {
            out = out.setAll(Map.of("final", a.finalOutcome().kind(), "finalCode", code(a.finalOutcome())));
        }
        return started(out.remove("status"));
    }

    private static String code(Outcome o) {
        String c = PaymentMix.declineCode(o);
        return c == null ? "" : c;
    }

    private Session started(Session s) {
        return s.set("t0", System.nanoTime());
    }

    /** Records the request just finished; a missing status means no 200 (error, timeout, refused). */
    private Session recorded(Session s, Endpoint endpoint) {
        long t0 = s.getLong("t0");
        long now = System.nanoTime();
        boolean ok = s.contains("status") && s.getInt("status") == 200;
        int phase = profile.phaseAt((t0 - startNanos) / 1_000_000);
        int finishedIn = profile.phaseAt((now - startNanos) / 1_000_000);
        recorder.record(phase, finishedIn, endpoint, (now - t0) / 1_000, ok);
        Session out = s.set("ok", ok);
        if (!ok) {
            out = out.set("next", "STOP"); // stop this intent
        }
        return out;
    }

    private long elapsedMillis() {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    // ------------------------------------------------------------------ bodies

    private String routeBody(Session s) {
        return "{\"intentId\":" + s.getLong("intentId") + ",\"method\":\"" + s.getString("method")
                + "\",\"amountPaise\":" + s.getLong("amount") + ",\"bank\":\"" + s.getString("bank") + "\"}";
    }

    private String outcomeBody(Session s) {
        return "{\"attemptKey\":\"" + s.getString("attemptKey") + "\",\"outcome\":\"" + s.getString("response") + "\""
                + codeField(s.getString("responseCode")) + ",\"latencyMs\":" + s.getLong("latencyMs") + "}";
    }

    private String webhookBody(Session s) {
        String key = s.getString("attemptKey");
        return "{\"eventId\":\"lt-" + key + "\",\"attemptKey\":\"" + key + "\",\"outcome\":\"" + s.getString("final")
                + "\"" + codeField(s.getString("finalCode")) + "}";
    }

    private static String codeField(String code) {
        return code.isEmpty() ? "" : ",\"declineCode\":\"" + code + "\"";
    }

    private String summary(LatencyReport.Level l) {
        Stats r = l.route();
        return String.format(java.util.Locale.ROOT,
                "level %d intents/s: %s%s; %.0f req/s, route p50 %s / p99 %s / p999 %s ms, errors %d/%d",
                l.offered(), l.verdict(slo), l.saturated(slo) ? " (saturated)" : "", l.requestsPerSecond(), LatencyReport.ms(r.p50()),
                LatencyReport.ms(r.p99()), LatencyReport.ms(r.p999()), l.total().errors(), l.total().count());
    }
}
