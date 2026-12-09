package io.railguard.sim.scenario;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.status.StatusCheckLimits;
import io.railguard.sim.dist.LogNormal;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A simulated world and run window, as written in a scenario YAML file. Every field is required; the
 * nested records validate themselves, so a loaded scenario is always internally consistent.
 *
 * @param name              scenario name
 * @param description       what the scenario represents
 * @param start             run start, ISO-8601 with offset, on a whole minute (e.g. {@code 2025-03-26T00:00:00+05:30});
 *                          its offset defines local time for hours of day and peak windows
 * @param durationHours     length of the arrival window
 * @param intents           expected number of payment intents over the window
 * @param peakWindows       local-time peak windows (NPCI peak hours); arrivals and PSP load rise inside them
 * @param arrivals          daily arrival shape
 * @param methods           payment-method mix and per-method behaviour
 * @param amountBands       amount bands, ascending by lower bound, first starting at 0
 * @param psps              payment service providers
 * @param banks             payer banks
 * @param outcomes          outcome-model knobs that are not per PSP or bank
 * @param webhooks          webhook delivery for indeterminate attempts
 * @param statusApiOverload what happens to a bank whose status API is called over capacity
 * @param statusCheckLimits NPCI status-check limits and per-bank check budgets (DESIGN §7), used by the
 *                          router's gate and by the auditor
 * @param incidents         time-bounded changes to the world (outages, spikes, surges); empty for an
 *                          ordinary day
 */
public record Scenario(
        String name,
        String description,
        String start,
        int durationHours,
        long intents,
        List<PeakWindow> peakWindows,
        Arrivals arrivals,
        List<MethodSpec> methods,
        List<AmountBand> amountBands,
        List<PspSpec> psps,
        List<BankSpec> banks,
        OutcomeSpec outcomes,
        WebhookSpec webhooks,
        OverloadSpec statusApiOverload,
        StatusCheckLimits statusCheckLimits,
        List<Incident> incidents) {

    private static final double SHARE_TOLERANCE = 1e-6;

    public Scenario {
        requireNonBlank("name", name);
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(start, "start");
        OffsetDateTime parsedStart = parseStart(start);
        if (parsedStart.getSecond() != 0 || parsedStart.getNano() != 0) {
            throw new IllegalArgumentException("start must be on a whole minute: " + start);
        }
        if (durationHours <= 0) {
            throw new IllegalArgumentException("durationHours must be positive: " + durationHours);
        }
        if (intents <= 0) {
            throw new IllegalArgumentException("intents must be positive: " + intents);
        }
        peakWindows = List.copyOf(Objects.requireNonNull(peakWindows, "peakWindows"));
        Objects.requireNonNull(arrivals, "arrivals");
        methods = nonEmpty("methods", methods);
        amountBands = nonEmpty("amountBands", amountBands);
        psps = nonEmpty("psps", psps);
        banks = nonEmpty("banks", banks);
        Objects.requireNonNull(outcomes, "outcomes");
        Objects.requireNonNull(webhooks, "webhooks");
        Objects.requireNonNull(statusApiOverload, "statusApiOverload");
        Objects.requireNonNull(statusCheckLimits, "statusCheckLimits");
        incidents = List.copyOf(Objects.requireNonNull(incidents, "incidents"));

        var seenMethods = EnumSet.noneOf(PaymentMethod.class);
        for (MethodSpec m : methods) {
            if (!seenMethods.add(m.method())) {
                throw new IllegalArgumentException("method listed twice: " + m.method());
            }
        }
        requireSharesSumToOne("methods", methods.stream().mapToDouble(MethodSpec::share).sum());
        requireSharesSumToOne("banks", banks.stream().mapToDouble(BankSpec::share).sum());
        requireUniqueIds("psps", psps.stream().map(PspSpec::id).toList());
        requireUniqueIds("banks", banks.stream().map(BankSpec::id).toList());
        if (amountBands.getFirst().minPaise() != 0) {
            throw new IllegalArgumentException("first amount band must start at 0 paise");
        }
        for (int i = 1; i < amountBands.size(); i++) {
            if (amountBands.get(i).minPaise() <= amountBands.get(i - 1).minPaise()) {
                throw new IllegalArgumentException("amount bands must be strictly ascending by minPaise");
            }
        }
        for (PspSpec psp : psps) {
            for (MethodSpec m : methods) {
                if (!psp.techDeclineRate().containsKey(m.method())) {
                    throw new IllegalArgumentException(
                            "psp " + psp.id() + " has no techDeclineRate for method " + m.method());
                }
            }
        }
        validateIncidents(parsedStart.toInstant().toEpochMilli(), durationHours, psps, banks, methods, incidents);
    }

    /** Copy with a different expected intent count (e.g. a smaller run in tests). */
    public Scenario withIntents(long newIntents) {
        return new Scenario(name, description, start, durationHours, newIntents, peakWindows, arrivals, methods,
                amountBands, psps, banks, outcomes, webhooks, statusApiOverload, statusCheckLimits, incidents);
    }

    public OffsetDateTime startTime() {
        return parseStart(start);
    }

    public long startMillis() {
        return startTime().toInstant().toEpochMilli();
    }

    public long endMillis() {
        return startMillis() + durationHours * 3_600_000L;
    }

    /** Local-time window {@code [from, to)}, e.g. {@code 10:00}–{@code 13:00}. Must not cross midnight. */
    public record PeakWindow(String from, String to) {
        public PeakWindow {
            int f = minuteOfDay("from", from);
            int t = minuteOfDay("to", to);
            if (t <= f) {
                throw new IllegalArgumentException("peak window must end after it starts: " + from + "-" + to);
            }
        }

        public int fromMinute() {
            return minuteOfDay("from", from);
        }

        public int toMinute() {
            return minuteOfDay("to", to);
        }

        private static int minuteOfDay(String field, String value) {
            Objects.requireNonNull(value, field);
            if (value.equals("24:00")) {
                return 24 * 60;
            }
            try {
                LocalTime time = LocalTime.parse(value);
                if (time.getSecond() != 0 || time.getNano() != 0) {
                    throw new IllegalArgumentException("peak window " + field + " must be HH:mm: " + value);
                }
                return time.getHour() * 60 + time.getMinute();
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("peak window " + field + " must be HH:mm: " + value, e);
            }
        }
    }

    /**
     * Arrival intensity: {@code hourlyShape[h]} is the relative rate during local hour {@code h}; inside
     * a peak window it is multiplied by {@code peakMultiplier}. Scaled so the expected total is
     * {@code intents}.
     */
    public record Arrivals(List<Double> hourlyShape, double peakMultiplier) {
        public Arrivals {
            hourlyShape = List.copyOf(Objects.requireNonNull(hourlyShape, "hourlyShape"));
            if (hourlyShape.size() != 24) {
                throw new IllegalArgumentException("hourlyShape needs 24 values, has " + hourlyShape.size());
            }
            double sum = 0;
            for (double w : hourlyShape) {
                if (!(w >= 0) || Double.isInfinite(w)) {
                    throw new IllegalArgumentException("hourlyShape values must be non-negative: " + w);
                }
                sum += w;
            }
            if (!(sum > 0)) {
                throw new IllegalArgumentException("hourlyShape must not be all zero");
            }
            if (!(peakMultiplier > 0) || Double.isInfinite(peakMultiplier)) {
                throw new IllegalArgumentException("peakMultiplier must be positive: " + peakMultiplier);
            }
        }
    }

    /**
     * One payment method.
     *
     * @param share               fraction of intents using it
     * @param businessDeclineRate probability of a business decline (before the amount-band multiplier)
     * @param pendingMultiplier   multiplies the bank's pending rate (UPI 1.0; cards rarely pend)
     * @param amountPaise         amount distribution in paise
     */
    public record MethodSpec(
            PaymentMethod method, double share, double businessDeclineRate, double pendingMultiplier,
            LogNormal amountPaise) {
        public MethodSpec {
            Objects.requireNonNull(method, "method");
            probability("methods.share", share);
            probability("methods.businessDeclineRate", businessDeclineRate);
            nonNegative("methods.pendingMultiplier", pendingMultiplier);
            Objects.requireNonNull(amountPaise, "amountPaise");
        }
    }

    /** Amount band starting at {@code minPaise} (inclusive); business declines scale with the band. */
    public record AmountBand(String name, long minPaise, double businessDeclineMultiplier) {
        public AmountBand {
            requireNonBlank("amountBands.name", name);
            if (minPaise < 0) {
                throw new IllegalArgumentException("amountBands.minPaise must be non-negative: " + minPaise);
            }
            nonNegative("amountBands.businessDeclineMultiplier", businessDeclineMultiplier);
        }
    }

    /**
     * One PSP.
     *
     * @param feePaise          fee per attempt in paise
     * @param latencyMs         response latency distribution (ms), capped just below {@code timeoutMs}
     * @param timeoutMs         time after which the router stops waiting and records a timeout
     * @param timeoutRate       probability the PSP does not answer in time
     * @param techDeclineRate   PSP-side technical-decline probability per method
     * @param pendingMultiplier multiplies the bank's pending rate for attempts through this PSP
     */
    public record PspSpec(
            String id, long feePaise, LogNormal latencyMs, long timeoutMs, double timeoutRate,
            Map<PaymentMethod, Double> techDeclineRate, double pendingMultiplier) {
        public PspSpec {
            requireNonBlank("psps.id", id);
            if (feePaise < 0) {
                throw new IllegalArgumentException("psps.feePaise must be non-negative: " + feePaise);
            }
            Objects.requireNonNull(latencyMs, "latencyMs");
            if (timeoutMs <= 1) {
                throw new IllegalArgumentException("psps.timeoutMs must be > 1: " + timeoutMs);
            }
            probability("psps.timeoutRate", timeoutRate);
            techDeclineRate = Map.copyOf(Objects.requireNonNull(techDeclineRate, "techDeclineRate"));
            techDeclineRate.values().forEach(v -> probability("psps.techDeclineRate", v));
            nonNegative("psps.pendingMultiplier", pendingMultiplier);
        }
    }

    /**
     * One payer bank.
     *
     * @param share                     fraction of intents from this bank
     * @param techDeclineRate           bank-side technical-decline probability
     * @param pendingRate               probability a UPI attempt goes pending
     * @param pendingSuccessProbability probability a pending attempt eventually succeeds
     * @param pendingDelayMs            time from pending response to the true outcome (mixture, ms)
     * @param statusApiCapacityPerSecond status-API calls per second the bank absorbs
     */
    public record BankSpec(
            String id, double share, double techDeclineRate, double pendingRate, double pendingSuccessProbability,
            List<MixtureComponent> pendingDelayMs, int statusApiCapacityPerSecond) {
        public BankSpec {
            requireNonBlank("banks.id", id);
            probability("banks.share", share);
            probability("banks.techDeclineRate", techDeclineRate);
            probability("banks.pendingRate", pendingRate);
            probability("banks.pendingSuccessProbability", pendingSuccessProbability);
            pendingDelayMs = nonEmpty("banks.pendingDelayMs", pendingDelayMs);
            requireSharesSumToOne("banks.pendingDelayMs weights",
                    pendingDelayMs.stream().mapToDouble(MixtureComponent::weight).sum());
            if (statusApiCapacityPerSecond <= 0) {
                throw new IllegalArgumentException(
                        "banks.statusApiCapacityPerSecond must be positive: " + statusApiCapacityPerSecond);
            }
        }
    }

    /** Weighted log-normal component of a mixture. */
    public record MixtureComponent(double weight, double median, double sigma) {
        public MixtureComponent {
            probability("mixture weight", weight);
            new LogNormal(median, sigma);
        }

        public LogNormal distribution() {
            return new LogNormal(median, sigma);
        }
    }

    /**
     * @param peakTechDeclineMultiplier     multiplies PSP-side technical declines inside peak windows (load)
     * @param timeoutTrueSuccessProbability probability a timed-out attempt actually succeeded at the bank
     */
    public record OutcomeSpec(double peakTechDeclineMultiplier, double timeoutTrueSuccessProbability) {
        public OutcomeSpec {
            nonNegative("outcomes.peakTechDeclineMultiplier", peakTechDeclineMultiplier);
            probability("outcomes.timeoutTrueSuccessProbability", timeoutTrueSuccessProbability);
        }
    }

    /**
     * Webhooks for indeterminate (pending or timed-out) attempts, sent when the true outcome is final.
     *
     * @param deliveryProbability probability the webhook arrives; otherwise it is lost
     * @param delayMs             delivery delay after resolution (ms)
     */
    public record WebhookSpec(double deliveryProbability, LogNormal delayMs) {
        public WebhookSpec {
            probability("webhooks.deliveryProbability", deliveryProbability);
            Objects.requireNonNull(delayMs, "delayMs");
        }
    }

    /**
     * Status-API overload: a call over the bank's per-second capacity is refused and puts the bank in
     * overload for {@code durationMs}, during which its technical-decline rate is multiplied and its
     * timeout rate raised.
     */
    public record OverloadSpec(long durationMs, double techDeclineMultiplier, double timeoutRateAdd) {
        public OverloadSpec {
            if (durationMs < 0) {
                throw new IllegalArgumentException("statusApiOverload.durationMs must be non-negative: " + durationMs);
            }
            nonNegative("statusApiOverload.techDeclineMultiplier", techDeclineMultiplier);
            probability("statusApiOverload.timeoutRateAdd", timeoutRateAdd);
        }
    }

    // --- validation helpers ---

    private static void validateIncidents(long startMillis, int durationHours, List<PspSpec> psps,
            List<BankSpec> banks, List<MethodSpec> methods, List<Incident> incidents) {
        List<String> pspIds = psps.stream().map(PspSpec::id).toList();
        List<String> bankIds = banks.stream().map(BankSpec::id).toList();
        List<PaymentMethod> methodIds = methods.stream().map(MethodSpec::method).toList();
        long endMillis = startMillis + durationHours * 3_600_000L;
        requireUniqueIds("incidents", incidents.stream().map(Incident::name).toList());
        for (Incident incident : incidents) {
            String where = "incident " + incident.name() + ": ";
            for (String psp : incident.psps()) {
                if (!pspIds.contains(psp)) {
                    throw new IllegalArgumentException(where + "unknown psp " + psp);
                }
            }
            for (String bank : incident.banks()) {
                if (!bankIds.contains(bank)) {
                    throw new IllegalArgumentException(where + "unknown bank " + bank);
                }
            }
            for (PaymentMethod method : incident.methods()) {
                if (!methodIds.contains(method)) {
                    throw new IllegalArgumentException(where + "method not in scenario " + method);
                }
            }
            if (incident.startMillis() < startMillis || incident.endMillis() > endMillis) {
                throw new IllegalArgumentException(where + "must lie inside the run window");
            }
            boolean allPsps = Incident.coversAll(incident.psps(), pspIds);
            boolean allBanks = Incident.coversAll(incident.banks(), bankIds);
            boolean allMethods = Incident.coversAll(incident.methods(), methodIds);
            if (incident.effects().containsKey(Incident.EffectKind.ARRIVAL_MULTIPLIER)
                    && !(allPsps && allBanks && allMethods)) {
                throw new IllegalArgumentException(
                        where + "ARRIVAL_MULTIPLIER is global; list every psp, bank and method");
            }
            if (incident.effects().containsKey(Incident.EffectKind.STATUS_API_CAPACITY_MULTIPLIER)
                    && !(allPsps && allMethods)) {
                throw new IllegalArgumentException(
                        where + "STATUS_API_CAPACITY_MULTIPLIER depends on banks only; list every psp and method");
            }
        }
    }

    private static OffsetDateTime parseStart(String start) {
        try {
            return OffsetDateTime.parse(start);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("start must be ISO-8601 with offset: " + start, e);
        }
    }

    private static void requireNonBlank(String field, String value) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private static <T> List<T> nonEmpty(String field, List<T> list) {
        Objects.requireNonNull(list, field);
        if (list.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be empty");
        }
        return List.copyOf(list);
    }

    private static void probability(String field, double value) {
        if (!(value >= 0 && value <= 1)) {
            throw new IllegalArgumentException(field + " must be a probability in [0, 1]: " + value);
        }
    }

    private static void nonNegative(String field, double value) {
        if (!(value >= 0) || Double.isInfinite(value)) {
            throw new IllegalArgumentException(field + " must be non-negative and finite: " + value);
        }
    }

    private static void requireSharesSumToOne(String field, double sum) {
        if (Math.abs(sum - 1.0) > SHARE_TOLERANCE) {
            throw new IllegalArgumentException(field + " must sum to 1, sum to " + sum);
        }
    }

    private static void requireUniqueIds(String field, List<String> ids) {
        if (new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException(field + " ids must be unique: " + ids);
        }
    }
}
