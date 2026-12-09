package io.railguard.sim.scenario;

import io.railguard.core.payment.PaymentMethod;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A time-bounded change to the world: a PSP partial outage, a latency spike, a bank degradation, a
 * pending surge, a traffic rush. Attempts created while an incident is active, on one of its PSPs,
 * banks and methods, see its effects scaled by the incident's severity at that moment.
 *
 * <p>Targets are explicit lists, validated against the world by {@link Scenario}: no wildcards, so an
 * incident on "all PSPs" lists every PSP.
 *
 * @param name            short name, unique within the scenario
 * @param psps            PSPs affected
 * @param banks           payer banks affected
 * @param methods         payment methods affected
 * @param at              start, ISO-8601 with offset, on a whole minute, inside the run window
 * @param durationMinutes length; the incident is active on {@code [at, at + duration)}
 * @param shape           how severity evolves inside the window
 * @param effects         what changes at full severity
 */
public record Incident(
        String name, List<String> psps, List<String> banks, List<PaymentMethod> methods, String at,
        int durationMinutes, Shape shape, Map<EffectKind, Double> effects) {

    public Incident {
        Objects.requireNonNull(name, "incidents.name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("incidents.name must not be blank");
        }
        psps = nonEmptyUnique(name, "psps", psps);
        banks = nonEmptyUnique(name, "banks", banks);
        methods = nonEmptyUnique(name, "methods", methods);
        OffsetDateTime start = parseAt(name, at);
        if (start.getSecond() != 0 || start.getNano() != 0) {
            throw new IllegalArgumentException("incident " + name + ": at must be on a whole minute: " + at);
        }
        if (durationMinutes <= 0) {
            throw new IllegalArgumentException("incident " + name + ": durationMinutes must be positive");
        }
        Objects.requireNonNull(shape, "incidents.shape");
        shape.validateWithin(name, durationMinutes);
        effects = Map.copyOf(Objects.requireNonNull(effects, "incidents.effects"));
        if (effects.isEmpty()) {
            throw new IllegalArgumentException("incident " + name + ": effects must not be empty");
        }
        effects.forEach((kind, value) -> kind.validate(name, value));
    }

    public long startMillis() {
        return parseAt(name, at).toInstant().toEpochMilli();
    }

    public long endMillis() {
        return startMillis() + durationMinutes * 60_000L;
    }

    /** Severity in [0, 1] at {@code epochMillis}; 0 outside the window. */
    public double severityAt(long epochMillis) {
        long start = startMillis();
        long offset = epochMillis - start;
        long duration = durationMinutes * 60_000L;
        if (offset < 0 || offset >= duration) {
            return 0;
        }
        return shape.severity(offset, duration);
    }

    /** How severity evolves inside the window. */
    public enum ShapeType {
        /** Full severity for the whole window. */
        STEP,
        /** Linear rise over {@code rampUpMinutes}, hold, linear fall over the last {@code rampDownMinutes}. */
        RAMP,
        /** Full severity for the first {@code dutyCycle} share of every {@code periodMinutes}, zero otherwise. */
        FLAP
    }

    /**
     * Severity profile. Unused parameters must be neutral: STEP needs zero ramps and period and duty
     * cycle 1; RAMP needs period 0 and duty cycle 1; FLAP needs zero ramps.
     */
    public record Shape(ShapeType type, int rampUpMinutes, int rampDownMinutes, int periodMinutes, double dutyCycle) {

        public Shape {
            Objects.requireNonNull(type, "shape.type");
            if (rampUpMinutes < 0 || rampDownMinutes < 0 || periodMinutes < 0) {
                throw new IllegalArgumentException("shape minutes must be non-negative");
            }
            switch (type) {
                case STEP -> requireNeutral(type, rampUpMinutes == 0 && rampDownMinutes == 0 && periodMinutes == 0
                        && dutyCycle == 1.0);
                case RAMP -> {
                    requireNeutral(type, periodMinutes == 0 && dutyCycle == 1.0);
                    if (rampUpMinutes == 0 && rampDownMinutes == 0) {
                        throw new IllegalArgumentException("RAMP needs rampUpMinutes or rampDownMinutes > 0");
                    }
                }
                case FLAP -> {
                    requireNeutral(type, rampUpMinutes == 0 && rampDownMinutes == 0);
                    if (periodMinutes <= 0) {
                        throw new IllegalArgumentException("FLAP needs periodMinutes > 0");
                    }
                    if (!(dutyCycle > 0 && dutyCycle < 1)) {
                        throw new IllegalArgumentException("FLAP dutyCycle must be in (0, 1): " + dutyCycle);
                    }
                }
            }
        }

        void validateWithin(String incident, int durationMinutes) {
            if (rampUpMinutes + rampDownMinutes > durationMinutes) {
                throw new IllegalArgumentException(
                        "incident " + incident + ": ramps are longer than the incident (" + durationMinutes + " min)");
            }
            if (periodMinutes > durationMinutes) {
                throw new IllegalArgumentException(
                        "incident " + incident + ": FLAP period is longer than the incident");
            }
        }

        double severity(long offsetMillis, long durationMillis) {
            return switch (type) {
                case STEP -> 1.0;
                case RAMP -> {
                    long up = rampUpMinutes * 60_000L;
                    long down = rampDownMinutes * 60_000L;
                    if (offsetMillis < up) {
                        yield (double) offsetMillis / up;
                    }
                    long untilEnd = durationMillis - offsetMillis;
                    if (untilEnd <= down) {
                        yield (double) untilEnd / down;
                    }
                    yield 1.0;
                }
                case FLAP -> {
                    long period = periodMinutes * 60_000L;
                    yield (offsetMillis % period) < dutyCycle * period ? 1.0 : 0.0;
                }
            };
        }

        private static void requireNeutral(ShapeType type, boolean neutral) {
            if (!neutral) {
                throw new IllegalArgumentException(type + " shape has parameters it does not use; set ramps and"
                        + " period to 0 and dutyCycle to 1 unless the shape uses them");
            }
        }
    }

    /** What an incident changes. At severity s: adds become s·v, multipliers 1 + s·(v − 1), overrides move s of the way. */
    public enum EffectKind {
        /** Adds to the PSP-side technical-decline probability. */
        PSP_TECH_DECLINE_ADD(Kind.ADD),
        /** Adds to the bank-side technical-decline probability. */
        BANK_TECH_DECLINE_ADD(Kind.ADD),
        /** Adds to the timeout probability. */
        TIMEOUT_ADD(Kind.ADD),
        /** Adds to the pending probability. */
        PENDING_ADD(Kind.ADD),
        /** Overrides the probability that a pending attempt eventually succeeds. */
        PENDING_SUCCESS(Kind.OVERRIDE),
        /** Multiplies the time from pending to final outcome. */
        PENDING_DELAY_MULTIPLIER(Kind.MULTIPLIER),
        /** Multiplies the PSP's response latency (still capped below its timeout). */
        LATENCY_MULTIPLIER(Kind.MULTIPLIER),
        /** Multiplies the bank's status-API capacity. Depends on banks only; psps and methods must list all. */
        STATUS_API_CAPACITY_MULTIPLIER(Kind.MULTIPLIER),
        /** Multiplies the arrival rate. Global; psps, banks and methods must list all. */
        ARRIVAL_MULTIPLIER(Kind.MULTIPLIER);

        enum Kind { ADD, MULTIPLIER, OVERRIDE }

        private final Kind kind;

        EffectKind(Kind kind) {
            this.kind = kind;
        }

        boolean isAdd() {
            return kind == Kind.ADD;
        }

        boolean isMultiplier() {
            return kind == Kind.MULTIPLIER;
        }

        void validate(String incident, Double value) {
            Objects.requireNonNull(value, "effect " + this);
            boolean ok = switch (kind) {
                case ADD, OVERRIDE -> value >= 0 && value <= 1;
                case MULTIPLIER -> value > 0 && !Double.isInfinite(value);
            };
            if (!ok) {
                String expected = kind == Kind.MULTIPLIER ? "positive and finite" : "a probability in [0, 1]";
                throw new IllegalArgumentException(
                        "incident " + incident + ": effect " + this + " must be " + expected + ": " + value);
            }
        }
    }

    private static OffsetDateTime parseAt(String incident, String at) {
        Objects.requireNonNull(at, "incidents.at");
        try {
            return OffsetDateTime.parse(at);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("incident " + incident + ": at must be ISO-8601 with offset: " + at, e);
        }
    }

    private static <T> List<T> nonEmptyUnique(String incident, String field, List<T> values) {
        Objects.requireNonNull(values, "incidents." + field);
        if (values.isEmpty()) {
            throw new IllegalArgumentException("incident " + incident + ": " + field + " must not be empty");
        }
        if (new HashSet<>(values).size() != values.size()) {
            throw new IllegalArgumentException("incident " + incident + ": " + field + " listed twice: " + values);
        }
        return List.copyOf(values);
    }

    /** Whether {@code values} is exactly the set {@code all}, in any order. */
    static <T> boolean coversAll(List<T> values, List<T> all) {
        return values.size() == all.size() && new HashSet<>(values).containsAll(all);
    }
}
