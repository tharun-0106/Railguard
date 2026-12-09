package io.railguard.sim.scenario;

import static io.railguard.sim.scenario.TestScenarios.baselineWith;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.railguard.sim.world.Conditions;
import io.railguard.sim.world.IncidentSchedule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class IncidentTest {

    static final String START = "2025-09-01T00:00:00+05:30";
    static final long T0 = java.time.OffsetDateTime.parse("2025-09-01T10:00:00+05:30").toInstant().toEpochMilli();
    static final String ALL_PSPS = "[psp-a, psp-b, psp-c, psp-d]";
    static final String ALL_BANKS = "[bank-a, bank-b, bank-c, bank-d, bank-e, bank-f, bank-g, bank-h]";
    static final String ALL_METHODS = "[UPI_INTENT, UPI_COLLECT, CARD, NETBANKING]";

    /** One incident in YAML flow style; {@code shape} and {@code effects} are inner flow mappings. */
    static String incident(String name, String psps, String banks, String methods, String at, int minutes,
            String shape, String effects) {
        return "  - { name: " + name + ", psps: " + psps + ", banks: " + banks + ", methods: " + methods
                + ", at: \"" + at + "\", durationMinutes: " + minutes + ", shape: " + shape + ", effects: " + effects
                + " }\n";
    }

    static final String STEP = "{ type: STEP, rampUpMinutes: 0, rampDownMinutes: 0, periodMinutes: 0, dutyCycle: 1.0 }";

    static Scenario withIncidents(String... incidents) {
        return baselineWith("incidents: []", "incidents:\n" + String.join("", incidents));
    }

    static Incident single(String shape, int minutes) {
        return withIncidents(incident("x", "[psp-a]", ALL_BANKS, ALL_METHODS, "2025-09-01T10:00:00+05:30", minutes,
                shape, "{ PSP_TECH_DECLINE_ADD: 0.5 }")).incidents().getFirst();
    }

    @ParameterizedTest(name = "{0} at {1} s -> {2}")
    @CsvSource(delimiter = '|', value = {
        "STEP | -1    | 0",
        "STEP | 0     | 1",
        "STEP | 3599  | 1",
        "STEP | 3600  | 0",
        "RAMP | 0     | 0",
        "RAMP | 300   | 0.5",
        "RAMP | 600   | 1",
        "RAMP | 3000  | 1",
        "RAMP | 3300  | 0.5",
        "RAMP | 3599  | 0.0016666666666666668",
        "FLAP | 0     | 1",
        "FLAP | 299   | 1",
        "FLAP | 300   | 0",
        "FLAP | 599   | 0",
        "FLAP | 600   | 1",
    })
    void severityFollowsTheShape(String type, long offsetSeconds, double expected) {
        String shape = switch (type) {
            case "STEP" -> STEP;
            case "RAMP" -> "{ type: RAMP, rampUpMinutes: 10, rampDownMinutes: 10, periodMinutes: 0, dutyCycle: 1.0 }";
            default -> "{ type: FLAP, rampUpMinutes: 0, rampDownMinutes: 0, periodMinutes: 10, dutyCycle: 0.5 }";
        };
        Incident incident = single(shape, 60);

        assertThat(incident.severityAt(T0 + offsetSeconds * 1000)).isCloseTo(expected, within(1e-12));
    }

    @Test
    void effectsCombineAddsSumMultipliersMultiplyOverridesMoveInTurn() {
        Scenario s = withIncidents(
                incident("one", "[psp-a]", "[bank-a]", ALL_METHODS, "2025-09-01T10:00:00+05:30", 60, STEP,
                        "{ PSP_TECH_DECLINE_ADD: 0.2, LATENCY_MULTIPLIER: 3.0, PENDING_SUCCESS: 0.2 }"),
                incident("two", "[psp-a, psp-b]", "[bank-a]", ALL_METHODS, "2025-09-01T10:30:00+05:30", 60,
                        "{ type: RAMP, rampUpMinutes: 20, rampDownMinutes: 0, periodMinutes: 0, dutyCycle: 1.0 }",
                        "{ PSP_TECH_DECLINE_ADD: 0.1, LATENCY_MULTIPLIER: 5.0, PENDING_SUCCESS: 0.0 }"));
        IncidentSchedule schedule = IncidentSchedule.of(s);
        long t = T0 + 40 * 60_000L; // one at full severity, two at half

        Conditions c = schedule.conditions(0, 0, 0, t);

        assertThat(c.pspTechAdd()).isCloseTo(0.2 + 0.05, within(1e-12));
        assertThat(c.latencyMultiplier()).isCloseTo(3.0 * 3.0, within(1e-12));
        assertThat(c.pendingSuccess()).isCloseTo(0.2 + 0.5 * (0.0 - 0.2), within(1e-12));
        assertThat(schedule.conditions(0, 1, 0, t)).isSameAs(Conditions.NONE); // other bank
        assertThat(schedule.conditions(1, 0, 0, t).pspTechAdd()).isCloseTo(0.05, within(1e-12));
        assertThat(schedule.conditions(0, 0, 0, T0 - 1)).isSameAs(Conditions.NONE);
    }

    @Test
    void arrivalAndCapacityMultipliersFollowSeverity() {
        Scenario s = withIncidents(
                incident("rush", ALL_PSPS, ALL_BANKS, ALL_METHODS, "2025-09-01T10:00:00+05:30", 60, STEP,
                        "{ ARRIVAL_MULTIPLIER: 2.5 }"),
                incident("api", ALL_PSPS, "[bank-c]", ALL_METHODS, "2025-09-01T10:00:00+05:30", 30, STEP,
                        "{ STATUS_API_CAPACITY_MULTIPLIER: 0.2 }"));
        IncidentSchedule schedule = IncidentSchedule.of(s);

        assertThat(schedule.arrivalMultiplier(T0)).isEqualTo(2.5);
        assertThat(schedule.arrivalMultiplier(T0 + 3_600_000L)).isEqualTo(1.0);
        assertThat(schedule.statusCapacityMultiplier(2, T0)).isCloseTo(0.2, within(1e-12));
        assertThat(schedule.statusCapacityMultiplier(1, T0)).isEqualTo(1.0);
        assertThat(schedule.statusCapacityMultiplier(2, T0 + 1_800_000L)).isEqualTo(1.0);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "unknown psp | [psp-z] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | STEP | { TIMEOUT_ADD: 0.1 } | unknown psp psp-z",
        "unknown bank | [psp-a] | [bank-z] | 2025-09-01T10:00:00+05:30 | 60 | STEP | { TIMEOUT_ADD: 0.1 } | unknown bank bank-z",
        "before the run | [psp-a] | [bank-a] | 2025-08-31T23:00:00+05:30 | 60 | STEP | { TIMEOUT_ADD: 0.1 } | inside the run window",
        "after the run | [psp-a] | [bank-a] | 2025-09-01T23:30:00+05:30 | 60 | STEP | { TIMEOUT_ADD: 0.1 } | inside the run window",
        "not on a minute | [psp-a] | [bank-a] | 2025-09-01T10:00:30+05:30 | 60 | STEP | { TIMEOUT_ADD: 0.1 } | whole minute",
        "empty effects | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | STEP | {} | effects must not be empty",
        "add above one | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | STEP | { TIMEOUT_ADD: 1.5 } | TIMEOUT_ADD must be a probability",
        "zero multiplier | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | STEP | { LATENCY_MULTIPLIER: 0 } | must be positive",
        "unknown effect | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | STEP | { FOO_ADD: 0.1 } | FOO_ADD",
        "scoped arrivals | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | STEP | { ARRIVAL_MULTIPLIER: 2 } | ARRIVAL_MULTIPLIER is global",
        "psp-scoped capacity | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | STEP | { STATUS_API_CAPACITY_MULTIPLIER: 0.5 } | depends on banks only",
        "psp listed twice | [psp-a, psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | STEP | { TIMEOUT_ADD: 0.1 } | listed twice",
        "step with ramp | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | { type: STEP, rampUpMinutes: 5, rampDownMinutes: 0, periodMinutes: 0, dutyCycle: 1.0 } | { TIMEOUT_ADD: 0.1 } | does not use",
        "ramp too long | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | { type: RAMP, rampUpMinutes: 40, rampDownMinutes: 30, periodMinutes: 0, dutyCycle: 1.0 } | { TIMEOUT_ADD: 0.1 } | ramps are longer",
        "flap duty one | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | { type: FLAP, rampUpMinutes: 0, rampDownMinutes: 0, periodMinutes: 10, dutyCycle: 1.0 } | { TIMEOUT_ADD: 0.1 } | dutyCycle must be in (0, 1)",
        "flap no period | [psp-a] | [bank-a] | 2025-09-01T10:00:00+05:30 | 60 | { type: FLAP, rampUpMinutes: 0, rampDownMinutes: 0, periodMinutes: 0, dutyCycle: 0.5 } | { TIMEOUT_ADD: 0.1 } | periodMinutes > 0",
    })
    void rejectsInvalidIncidents(String name, String psps, String banks, String at, int minutes, String shape,
            String effects, String message) {
        String shapeYaml = shape.equals("STEP") ? STEP : shape;
        String yaml = TestScenarios.replaceOnce(TestScenarios.baselineYaml(), "incidents: []",
                "incidents:\n" + incident("bad", psps, banks, ALL_METHODS, at, minutes, shapeYaml, effects));

        assertThatThrownBy(() -> new ScenarioLoader().parse(yaml, "incident.yaml"))
                .isInstanceOf(ScenarioException.class)
                .hasMessageContaining(message);
    }

    @Test
    void incidentNamesMustBeUnique() {
        String one = incident("dup", "[psp-a]", "[bank-a]", ALL_METHODS, "2025-09-01T10:00:00+05:30", 10, STEP,
                "{ TIMEOUT_ADD: 0.1 }");

        assertThatThrownBy(() -> withIncidents(one, one))
                .isInstanceOf(ScenarioException.class)
                .hasMessageContaining("incidents ids must be unique");
    }

    @Test
    void baselineHasNoIncidentsAndDefaultLimits() {
        Scenario s = TestScenarios.baseline();

        assertThat(s.incidents()).isEmpty();
        assertThat(s.statusCheckLimits().minDelayMs()).isEqualTo(90_000);
        assertThat(s.statusCheckLimits().maxChecksPerAttempt()).isEqualTo(3);
        assertThat(s.statusCheckLimits().windowMs()).isEqualTo(7_200_000);
        assertThat(START).isEqualTo(s.start());
    }
}
