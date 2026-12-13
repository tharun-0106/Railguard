package io.railguard.service.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Live-router settings ({@code railguard.*}). The defaults in {@code application.yml} copy the
 * simulator's baseline world ({@code scenarios/baseline.yaml}) and the frozen outage-detector
 * configuration ({@code config/detector.yaml}). Router-core validates every value when the router is
 * built, so a bad setting stops the service at startup.
 *
 * @param seed          seed of the router's random streams; null draws one at startup (and logs it)
 * @param zoneOffset    local time offset for hours of day and peak windows, e.g. {@code +05:30}
 * @param psps          PSPs the router may choose, with fees and status-API endpoints
 * @param banks         payer banks and their agreed status-API capacity; other banks are refused
 * @param amountBands   lower bounds in paise of amount bands 1, 2, …; band 0 starts at 0
 * @param limits        NPCI status-check limits and per-bank budgets (DESIGN §7)
 * @param peakWindows   local peak windows, {@code HH:MM-HH:MM}
 * @param routing       routing policy
 * @param detector      outage detector (DESIGN §8.5)
 * @param resolver      how pending payments are resolved
 * @param cascade       cascade rules (DESIGN §8.6)
 * @param rebuildWindow how much history is replayed into the router's state at startup
 */
@ConfigurationProperties("railguard")
public record RailguardProperties(Long seed, String zoneOffset, List<Psp> psps, List<Bank> banks,
        List<Long> amountBands, Limits limits, List<String> peakWindows, Routing routing, Detector detector,
        Resolver resolver, Cascade cascade, Duration rebuildWindow) {

    public RailguardProperties {
        Objects.requireNonNull(zoneOffset, "railguard.zone-offset");
        psps = List.copyOf(Objects.requireNonNull(psps, "railguard.psps"));
        banks = List.copyOf(Objects.requireNonNull(banks, "railguard.banks"));
        amountBands = List.copyOf(Objects.requireNonNull(amountBands, "railguard.amount-bands"));
        Objects.requireNonNull(limits, "railguard.limits");
        peakWindows = List.copyOf(Objects.requireNonNull(peakWindows, "railguard.peak-windows"));
        Objects.requireNonNull(routing, "railguard.routing");
        Objects.requireNonNull(detector, "railguard.detector");
        Objects.requireNonNull(resolver, "railguard.resolver");
        Objects.requireNonNull(cascade, "railguard.cascade");
        Objects.requireNonNull(rebuildWindow, "railguard.rebuild-window");
    }

    /**
     * @param statusUrl base URL of the PSP's status API ({@code GET {statusUrl}/{attemptKey}}); null if none
     */
    public record Psp(String id, long feePaise, URI statusUrl) {
        public Psp {
            Objects.requireNonNull(id, "psp id");
        }
    }

    public record Bank(String id, int statusApiCapacityPerSecond) {
        public Bank {
            Objects.requireNonNull(id, "bank id");
        }
    }

    public record Limits(Duration minDelay, int maxChecksPerAttempt, Duration window, double tokenRateFraction,
            int burstSeconds, double peakNonCustomerFraction) {
        public Limits {
            Objects.requireNonNull(minDelay, "minDelay");
            Objects.requireNonNull(window, "window");
        }
    }

    /**
     * @param policy    {@code ts} or {@code ts-pa} (pending-aware)
     * @param kappa     κ of the feedback-cost term (DESIGN §8.3); 0 for none
     * @param eliminate whether the outage detector excludes unhealthy PSPs (DESIGN §8.5)
     */
    public record Routing(String policy, double kappa, boolean eliminate) {
        public Routing {
            Objects.requireNonNull(policy, "routing.policy");
        }
    }

    /** {@link io.railguard.core.health.CusumDetector.Config} plus the elimination probe share ρ. */
    public record Detector(double shift, double alarmThreshold, double downThreshold, double recoveryThreshold,
            Duration cooldown, Duration referenceHalfLife, double priorRate, double priorWeight, double minRate,
            double probeShare) {
        public Detector {
            Objects.requireNonNull(cooldown, "detector.cooldown");
            Objects.requireNonNull(referenceHalfLife, "detector.reference-half-life");
        }
    }

    /**
     * @param type            {@code voi}, {@code voi-u} (urgency only) or {@code schedule}
     * @param checksPerIntent status checks a check allocator earns per routed intent
     * @param tick            allocation tick
     * @param statusTimeout   timeout of one call to a PSP status API
     */
    public record Resolver(String type, double checksPerIntent, Duration tick, Duration statusTimeout) {
        public Resolver {
            Objects.requireNonNull(type, "resolver.type");
            Objects.requireNonNull(tick, "resolver.tick");
            Objects.requireNonNull(statusTimeout, "resolver.status-timeout");
        }
    }

    public record Cascade(int maxAttempts, Duration userBudget) {
        public Cascade {
            Objects.requireNonNull(userBudget, "cascade.user-budget");
        }
    }
}
