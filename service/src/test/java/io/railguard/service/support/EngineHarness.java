package io.railguard.service.support;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.service.config.RailguardProperties;
import io.railguard.service.engine.Outcomes;
import io.railguard.service.engine.RouterEngine;
import io.railguard.service.metrics.RouterMetrics;
import java.time.Instant;

/**
 * A router engine on an in-memory store with a manual clock, no background waker (tests call
 * {@link RouterEngine#runDue()}) and status-API answers queued until the test releases them.
 */
public final class EngineHarness {

    /** 2025-09-01 02:00 IST: off-peak. */
    public static final long T0 = Instant.parse("2025-08-31T20:30:00Z").toEpochMilli();

    public final ManualClock clock = new ManualClock(T0);
    public final QueuedExecutor answers = new QueuedExecutor();
    public final StubPspStatus psp = new StubPspStatus();
    public final InMemoryRouterStore store;
    public final RailguardProperties props;
    public SimpleMeterRegistry registry;
    public RouterEngine engine;

    public EngineHarness(RailguardProperties props) {
        this(props, new InMemoryRouterStore());
    }

    public EngineHarness(RailguardProperties props, InMemoryRouterStore store) {
        this.props = props;
        this.store = store;
        start();
    }

    /** A fresh engine rebuilt from the store, as after a process restart; unanswered checks are lost. */
    public RouterEngine restart() {
        answers.clear();
        return start();
    }

    private RouterEngine start() {
        registry = new SimpleMeterRegistry();
        RouterMetrics metrics = new RouterMetrics(registry,
                props.psps().stream().map(RailguardProperties.Psp::id).toList(),
                props.banks().stream().map(RailguardProperties.Bank::id).toList());
        engine = new RouterEngine(props, store, clock, (t, wake) -> { }, answers, psp, metrics, 42);
        engine.rebuild();
        return engine;
    }

    public RouterEngine.RouteResult route(long intentId, String bank) {
        return engine.route(new RouterEngine.RouteCommand(intentId, PaymentMethod.UPI_INTENT, 30_000, bank));
    }

    public RouterEngine.ResponseResult respond(String attemptKey, Outcomes.Kind kind, String code) {
        return engine.respond(new RouterEngine.ResponseCommand(attemptKey, kind, code, 900));
    }

    public RouterEngine.WebhookResult webhook(String psp, String eventId, String attemptKey, Outcomes.Kind kind,
            String code) {
        return engine.webhook(new RouterEngine.WebhookCommand(psp, eventId, attemptKey, kind, code));
    }

    /** Moves the clock and runs every task due by then. */
    public void advance(long millis) {
        clock.advance(millis);
        engine.runDue();
    }
}
