package io.railguard.service.web;

import io.railguard.core.routing.Decision;
import io.railguard.service.engine.NotFoundException;
import io.railguard.service.engine.RouterEngine;
import io.railguard.service.store.RouterStore;
import io.railguard.service.store.Rows;
import io.railguard.service.web.ApiTypes.AttemptView;
import io.railguard.service.web.ApiTypes.CandidateView;
import io.railguard.service.web.ApiTypes.CheckView;
import io.railguard.service.web.ApiTypes.DecisionView;
import io.railguard.service.web.ApiTypes.OutcomeRequest;
import io.railguard.service.web.ApiTypes.OutcomeView;
import io.railguard.service.web.ApiTypes.PaymentView;
import io.railguard.service.web.ApiTypes.QueueView;
import io.railguard.service.web.ApiTypes.RouteRequest;
import io.railguard.service.web.ApiTypes.RouteResponse;
import io.railguard.service.web.ApiTypes.WebhookRequest;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The live router's v1 API (DESIGN §12). Errors are problem+json ({@link ProblemHandler}). */
@RestController
@RequestMapping("/v1")
public class RouterController {

    private final RouterEngine engine;
    private final RouterStore store;

    public RouterController(RouterEngine engine, RouterStore store) {
        this.engine = engine;
        this.store = store;
    }

    @PostMapping("/route")
    public RouteResponse route(@Valid @RequestBody RouteRequest r) {
        RouterEngine.RouteResult result = engine.route(
                new RouterEngine.RouteCommand(r.intentId(), r.method(), r.amountPaise(), r.bank()));
        return RouteResponse.of(result.intentId(), result.attemptNumber(), result.attemptKey(), result.decision());
    }

    @PostMapping("/outcomes")
    public RouterEngine.ResponseResult outcome(@Valid @RequestBody OutcomeRequest r) {
        return engine.respond(
                new RouterEngine.ResponseCommand(r.attemptKey(), r.outcome(), r.declineCode(), r.latencyMs()));
    }

    @PostMapping("/webhooks/{psp}")
    public RouterEngine.WebhookResult webhook(@PathVariable String psp, @Valid @RequestBody WebhookRequest r) {
        return engine.webhook(
                new RouterEngine.WebhookCommand(psp, r.eventId(), r.attemptKey(), r.outcome(), r.declineCode()));
    }

    @GetMapping("/payments/{intentId}")
    public PaymentView payment(@PathVariable long intentId) {
        Rows.Intent intent = store.intent(intentId)
                .orElseThrow(() -> new NotFoundException("unknown intent " + intentId));
        Map<Long, Rows.DecisionRow> decisions = new HashMap<>(); // lookup only
        for (Rows.DecisionRow d : store.decisionsOf(intentId)) {
            decisions.put(d.attemptId(), d);
        }
        List<Rows.StatusCheck> checks = store.statusChecksOf(intentId);
        List<AttemptView> attempts = store.attemptsOf(intentId).stream().map(a -> {
            Rows.DecisionRow d = decisions.get(a.attemptId());
            return new AttemptView(a.attemptNumber(), a.attemptKey(), a.psp(), instant(a.createdAt()),
                    d == null ? null : decision(d), outcome(a.response(), a.respondedAt()), a.latencyMs(),
                    outcome(a.finalOutcome(), a.finalAt()), a.finalSource() == null ? null : a.finalSource().name(),
                    checks.stream().filter(c -> c.attemptId() == a.attemptId())
                            .map(c -> new CheckView(instant(c.sentAt()), c.customerInitiated(), c.result(),
                                    c.resultCode(), instant(c.answeredAt())))
                            .toList());
        }).toList();
        return new PaymentView(intent.intentId(), intent.state(), intent.method(), intent.amountPaise(),
                intent.amountBand(), intent.bank(), instant(intent.createdAt()), attempts);
    }

    @GetMapping("/health/psps")
    public List<RouterEngine.PspHealth> health() {
        return engine.health();
    }

    @GetMapping("/checks/queue")
    public List<QueueView> queue() {
        return engine.checkQueue().stream()
                .map(e -> new QueueView(e.attemptKey(), e.intentId(), e.psp(), e.bank(), e.kind(),
                        instant(e.createdAt()), instant(e.respondedAt()), e.checksSent(), e.checksInWindow(), e.gate(),
                        e.deferredBy(), instant(e.notBefore()), e.score()))
                .toList();
    }

    private static DecisionView decision(Rows.DecisionRow row) {
        Decision d = row.decision();
        return new DecisionView(d.policy(), d.propensity(),
                d.candidates().stream().map(c -> new CandidateView(c.psp(), c.score())).toList(), d.reason(),
                instant(row.decidedAt()));
    }

    private static OutcomeView outcome(Rows.StoredOutcome o, Long at) {
        return o == null ? null : new OutcomeView(o.kind(), o.code(), instant(at));
    }

    private static Instant instant(Long millis) {
        return millis == null ? null : Instant.ofEpochMilli(millis);
    }
}
