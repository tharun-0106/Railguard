package io.railguard.core.cascade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.cascade.IntentCascade.AwaitResolution;
import io.railguard.core.cascade.IntentCascade.Cascade;
import io.railguard.core.cascade.IntentCascade.State;
import io.railguard.core.cascade.IntentCascade.Stop;
import io.railguard.core.cascade.IntentCascade.StopReason;
import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class IntentCascadeTest {

    static final List<String> PSPS = List.of("psp-a", "psp-b", "psp-c");
    static final Outcome TECH = new Outcome.TechnicalDecline(DeclineCodes.PSP_GATEWAY_ERROR);
    static final Outcome BUSINESS = new Outcome.BusinessDecline(DeclineCodes.UPI_INSUFFICIENT_FUNDS);
    static final long T0 = 1_000_000;

    static IntentCascade cascade() {
        return new IntentCascade(42, PSPS, CascadeRules.defaults());
    }

    static Stream<Arguments> firstResponses() {
        return Stream.of(
                Arguments.of(Outcome.SUCCESS, State.SUCCEEDED, new Stop(StopReason.SUCCEEDED)),
                Arguments.of(BUSINESS, State.FAILED_DEFINITE, new Stop(StopReason.BUSINESS_DECLINE)),
                Arguments.of(Outcome.PENDING, State.INDETERMINATE, new AwaitResolution()),
                Arguments.of(Outcome.TIMEOUT, State.INDETERMINATE, new AwaitResolution()),
                Arguments.of(TECH, State.CASCADING,
                        new Cascade(java.util.Set.of("psp-b", "psp-c"), new AttemptKey(42, 2))));
    }

    @ParameterizedTest
    @MethodSource("firstResponses")
    void firstResponseDecidesWhatHappensNext(Outcome response, State state, IntentCascade.Next next) {
        IntentCascade c = cascade();
        assertThat(c.begin("psp-a", T0)).isEqualTo(new AttemptKey(42, 1));
        assertThat(c.onResponse(response, T0 + 1_000)).isEqualTo(next);
        assertThat(c.state()).isEqualTo(state);
    }

    @Test
    void cascadeGoesToAnUntriedPspInGivenOrderWithTheNextKey() {
        IntentCascade c = cascade();
        c.begin("psp-b", T0);
        Cascade next = (Cascade) c.onResponse(TECH, T0 + 1_000);
        assertThat(next.untried()).containsExactly("psp-a", "psp-c");
        assertThat(c.eligible()).containsExactly("psp-a", "psp-c");
        assertThat(c.begin("psp-c", T0 + 1_000)).isEqualTo(next.next());
        assertThat(next.next().value()).isEqualTo("42-2");
        assertThat(c.tried()).containsExactly("psp-b", "psp-c");
    }

    @Test
    void secondTechnicalDeclineStopsAtMaxAttempts() {
        IntentCascade c = cascade();
        c.begin("psp-a", T0);
        c.onResponse(TECH, T0 + 1_000);
        c.begin("psp-b", T0 + 1_000);
        assertThat(c.onResponse(TECH, T0 + 2_000)).isEqualTo(new Stop(StopReason.MAX_ATTEMPTS));
        assertThat(c.isTerminal()).isTrue();
    }

    @Test
    void technicalDeclineAfterTheUserBudgetStops() {
        IntentCascade c = cascade();
        c.begin("psp-a", T0);
        assertThat(c.onResponse(TECH, T0 + 60_001)).isEqualTo(new Stop(StopReason.USER_TIME_BUDGET));
        IntentCascade edge = cascade();
        edge.begin("psp-a", T0);
        assertThat(edge.onResponse(TECH, T0 + 60_000)).isInstanceOf(Cascade.class);
    }

    @Test
    void noUntriedPspStops() {
        IntentCascade c = new IntentCascade(1, List.of("only"), new CascadeRules(3, 60_000));
        c.begin("only", T0);
        assertThat(c.onResponse(TECH, T0)).isEqualTo(new Stop(StopReason.NO_UNTRIED_PSP));
    }

    @Test
    void maxAttemptsOfOneNeverCascades() {
        IntentCascade c = new IntentCascade(1, PSPS, new CascadeRules(1, 60_000));
        c.begin("psp-a", T0);
        assertThat(c.onResponse(TECH, T0)).isEqualTo(new Stop(StopReason.MAX_ATTEMPTS));
    }

    @Test
    void indeterminateEndsWhenResolvedEvenAsATechnicalDecline() {
        IntentCascade c = cascade();
        c.begin("psp-a", T0);
        c.onResponse(Outcome.TIMEOUT, T0 + 30_000);
        assertThat(c.onResolved(TECH)).isEqualTo(new Stop(StopReason.RESOLVED_AFTER_INDETERMINATE));
        assertThat(c.state()).isEqualTo(State.FAILED_DEFINITE);
        assertThatThrownBy(() -> c.begin("psp-b", T0 + 31_000)).isInstanceOf(IllegalStateException.class);

        IntentCascade s = cascade();
        s.begin("psp-a", T0);
        s.onResponse(Outcome.PENDING, T0 + 1_000);
        s.onResolved(Outcome.SUCCESS);
        assertThat(s.state()).isEqualTo(State.SUCCEEDED);
    }

    @Test
    void illegalStepsAreRefused() {
        IntentCascade c = cascade();
        assertThatThrownBy(() -> c.onResponse(Outcome.SUCCESS, T0)).isInstanceOf(IllegalStateException.class);
        c.begin("psp-a", T0);
        assertThatThrownBy(() -> c.begin("psp-b", T0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> c.onResolved(Outcome.SUCCESS)).isInstanceOf(IllegalStateException.class);
        c.onResponse(Outcome.PENDING, T0);
        assertThatThrownBy(() -> c.begin("psp-b", T0)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> c.onResolved(Outcome.TIMEOUT)).isInstanceOf(IllegalArgumentException.class);

        IntentCascade t = cascade();
        t.begin("psp-a", T0);
        t.onResponse(TECH, T0);
        assertThatThrownBy(() -> t.begin("psp-a", T0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> t.begin("psp-x", T0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void attemptKeyIsAPureFunctionOfIntentAndAttempt() {
        assertThat(new AttemptKey(7, 2).value()).isEqualTo("7-2");
        assertThat(new AttemptKey(7, 2)).isEqualTo(new AttemptKey(7, 2));
        assertThat(new AttemptKey(7, 1).value()).isNotEqualTo(new AttemptKey(7, 2).value());
        assertThatThrownBy(() -> new AttemptKey(7, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
