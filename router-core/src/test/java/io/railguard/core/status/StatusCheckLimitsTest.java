package io.railguard.core.status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.status.StatusCheckLimits.BankBudget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class StatusCheckLimitsTest {

    static final StatusCheckLimits DEFAULTS = new StatusCheckLimits(90_000, 3, 7_200_000, 0.5, 2, 0.25);

    @ParameterizedTest(name = "capacity {0}/s -> {1} tokens/s, burst {2}, peak cap {3}")
    @CsvSource({
        "100, 50.0, 100, 25",
        "60,  30.0,  60, 15",
        "25,  12.5,  25,  6",
        "20,  10.0,  20,  5",
        "1,    0.5,   1,  1",
    })
    void budgetIsDerivedFromCapacity(int capacity, double tokensPerSecond, long burstTokens, int peakCap) {
        BankBudget budget = DEFAULTS.budgetFor(capacity);

        assertThat(budget.tokensPerSecond()).isEqualTo(tokensPerSecond);
        assertThat(budget.capacityMicros()).isEqualTo(burstTokens * BankBudget.MICROS_PER_TOKEN);
        assertThat(budget.peakNonCustomerPerSecond()).isEqualTo(peakCap);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "negative min delay       | -1 | 3 | 7200000 | 0.5 | 2 | 0.25",
        "zero checks              | 90000 | 0 | 7200000 | 0.5 | 2 | 0.25",
        "zero window              | 90000 | 3 | 0 | 0.5 | 2 | 0.25",
        "zero token fraction      | 90000 | 3 | 7200000 | 0 | 2 | 0.25",
        "token fraction above one | 90000 | 3 | 7200000 | 1.5 | 2 | 0.25",
        "zero burst               | 90000 | 3 | 7200000 | 0.5 | 0 | 0.25",
        "zero peak fraction       | 90000 | 3 | 7200000 | 0.5 | 2 | 0",
    })
    void rejectsInvalidLimits(String name, long minDelay, int max, long window, double rate, int burst, double peak) {
        assertThatThrownBy(() -> new StatusCheckLimits(minDelay, max, window, rate, burst, peak))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void peakCapIsNotLostToBinaryRounding() {
        StatusCheckLimits limits = new StatusCheckLimits(90_000, 3, 7_200_000, 0.5, 2, 0.35);

        assertThat(limits.budgetFor(20).peakNonCustomerPerSecond()).isEqualTo(7);
    }

    @Test
    void rejectsNonPositiveCapacity() {
        assertThatThrownBy(() -> DEFAULTS.budgetFor(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
