package io.railguard.service.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.railguard.core.health.HealthState;
import io.railguard.core.status.StatusCheckGate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * The live router's Micrometer meters (exposed at {@code /actuator/prometheus}):
 * <ul>
 *   <li>{@code railguard_decisions_total{policy,psp,attempt}}: routing decisions, first attempt or cascade;</li>
 *   <li>{@code railguard_attempt_finals_total{psp,outcome}}: final outcomes learned per attempt (response,
 *       webhook or status check), from which dashboards compute the success rate per PSP;</li>
 *   <li>{@code railguard_psp_health{psp,bank}}: 0 healthy, 1 degraded, 2 down; {@code bank="all"} is the
 *       PSP-level key;</li>
 *   <li>{@code railguard_checks_open}: indeterminate attempts waiting for resolution (the check queue);</li>
 *   <li>{@code railguard_status_checks_total{bank}}: status checks sent, whose rate is checks/s per bank;</li>
 *   <li>{@code railguard_status_check_results_total{result}}: answers of the status APIs;</li>
 *   <li>{@code railguard_gate_refusals_total{rule}}: check requests the gate deferred, by rule.</li>
 * </ul>
 * Thread-safe: counters are Micrometer's, gauges read atomics the router sets.
 */
public final class RouterMetrics {

    public static final String ALL_BANKS = "all";

    private final MeterRegistry registry;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> health = new ConcurrentHashMap<>();
    private final AtomicInteger openChecks = new AtomicInteger();
    private final AtomicLongArray refusals = new AtomicLongArray(StatusCheckGate.Rule.values().length);

    public RouterMetrics(MeterRegistry registry, List<String> psps, List<String> banks) {
        this.registry = registry;
        for (String psp : psps) {
            healthGauge(psp, ALL_BANKS);
            for (String bank : banks) {
                healthGauge(psp, bank);
            }
        }
        Gauge.builder("railguard.checks.open", openChecks, AtomicInteger::get)
                .description("Indeterminate attempts waiting for resolution").register(registry);
        for (StatusCheckGate.Rule rule : StatusCheckGate.Rule.values()) {
            FunctionCounter.builder("railguard.gate.refusals", refusals, a -> a.get(rule.ordinal()))
                    .description("Status-check requests the gate deferred").tag("rule", rule.name())
                    .register(registry);
        }
    }

    private void healthGauge(String psp, String bank) {
        AtomicInteger value = new AtomicInteger();
        health.put(psp + '|' + bank, value);
        Gauge.builder("railguard.psp.health", value, AtomicInteger::get)
                .description("Outage-detector state: 0 healthy, 1 degraded, 2 down")
                .tags("psp", psp, "bank", bank).register(registry);
    }

    public void decision(String policy, String psp, boolean firstAttempt) {
        counter("railguard.decisions", "policy", policy, "psp", psp, "attempt", firstAttempt ? "first" : "cascade")
                .increment();
    }

    /** A final outcome of an attempt became known; {@code kind} as {@link io.railguard.core.outcome.Outcome#kind()}. */
    public void finalOutcome(String psp, String kind) {
        counter("railguard.attempt.finals", "psp", psp, "outcome", kind.toLowerCase()).increment();
    }

    public void checkSent(String bank) {
        counter("railguard.status.checks", "bank", bank).increment();
    }

    public void checkAnswered(String result) {
        counter("railguard.status.check.results", "result", result.toLowerCase()).increment();
    }

    /** A detector key changed state; {@code bank} null for the PSP-level key. */
    public void health(String psp, String bank, HealthState state) {
        AtomicInteger value = health.get(psp + '|' + (bank == null ? ALL_BANKS : bank));
        if (value != null) {
            value.set(state.ordinal());
        }
    }

    public void openChecks(int open) {
        openChecks.set(open);
    }

    public void gateRefusals(StatusCheckGate.Rule rule, long total) {
        refusals.set(rule.ordinal(), total);
    }

    private Counter counter(String name, String... tags) {
        String key = name + String.join("|", tags);
        return counters.computeIfAbsent(key, k -> Counter.builder(name).tags(tags).register(registry));
    }
}
