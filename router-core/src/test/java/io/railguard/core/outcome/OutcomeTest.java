package io.railguard.core.outcome;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.status.StatusCheckResult;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class OutcomeTest {

    static Stream<Arguments> outcomes() {
        return Stream.of(
                Arguments.of(Outcome.SUCCESS, true, "SUCCESS"),
                Arguments.of(new Outcome.BusinessDecline(DeclineCodes.UPI_INSUFFICIENT_FUNDS), true, "BUSINESS_DECLINE"),
                Arguments.of(new Outcome.TechnicalDecline(DeclineCodes.UPI_CBS_OFFLINE), true, "TECHNICAL_DECLINE"),
                Arguments.of(Outcome.PENDING, false, "PENDING"),
                Arguments.of(Outcome.TIMEOUT, false, "TIMEOUT"));
    }

    @ParameterizedTest(name = "{2} final={1}")
    @MethodSource("outcomes")
    void finalityAndKind(Outcome outcome, boolean isFinal, String kind) {
        assertThat(outcome.isFinal()).isEqualTo(isFinal);
        assertThat(outcome.kind()).isEqualTo(kind);
    }

    @Test
    void businessDeclineRejectsTechnicalCode() {
        assertThatThrownBy(() -> new Outcome.BusinessDecline(DeclineCodes.PSP_GATEWAY_ERROR))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void technicalDeclineRejectsBusinessCode() {
        assertThatThrownBy(() -> new Outcome.TechnicalDecline(DeclineCodes.UPI_INVALID_PIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void resolvedStatusMustCarryAFinalOutcome() {
        assertThat(new StatusCheckResult.Resolved(Outcome.SUCCESS).outcome()).isEqualTo(Outcome.SUCCESS);
        assertThatThrownBy(() -> new StatusCheckResult.Resolved(Outcome.PENDING))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StatusCheckResult.Resolved(Outcome.TIMEOUT))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
