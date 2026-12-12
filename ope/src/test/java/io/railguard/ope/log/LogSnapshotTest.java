package io.railguard.ope.log;

import static io.railguard.ope.Logs.BUSINESS;
import static io.railguard.ope.Logs.T0;
import static io.railguard.ope.Logs.TECH;
import static io.railguard.ope.Logs.answered;
import static io.railguard.ope.Logs.pending;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.posterior.ResolutionSurvival.Kind;
import io.railguard.ope.Logs;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class LogSnapshotTest {

    static final long T = T0 + 600_000;

    static Stream<Arguments> rows() {
        return Stream.of(
                Arguments.of("final success", answered(1, "psp-a", 0.5, T0, Outcome.SUCCESS), new Censoring.Observed(1)),
                Arguments.of("final technical decline", answered(2, "psp-a", 0.5, T0, TECH), new Censoring.Observed(0)),
                Arguments.of("business decline is not a success", answered(3, "psp-a", 0.5, T0, BUSINESS),
                        new Censoring.Observed(0)),
                Arguments.of("pending learned before T", pending(4, "psp-b", 0.5, T0, T - 1, Outcome.SUCCESS),
                        new Censoring.Observed(1)),
                Arguments.of("pending learned exactly at T", pending(5, "psp-b", 0.5, T0, T, TECH),
                        new Censoring.Observed(0)),
                Arguments.of("pending learned after T", pending(6, "psp-b", 0.5, T0, T + 1, Outcome.SUCCESS),
                        new Censoring.PendingAtCutoff(Kind.PENDING, 600_000 - 1_000)),
                Arguments.of("pending never learned", pending(7, "psp-b", 0.5, T0, LogRecord.NEVER, null),
                        new Censoring.PendingAtCutoff(Kind.PENDING, 600_000 - 1_000)),
                Arguments.of("timeout keeps its kind", new LogRecord(8, Logs.ctx(8, "bank-a"), T0, Logs.AB, "psp-a", 0.5,
                        ResponseKind.TIMEOUT, T0 + 30_000, LogRecord.NEVER, null),
                        new Censoring.PendingAtCutoff(Kind.TIMEOUT, 570_000)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void snapshotShowsWhatWasKnownAtT(String name, LogRecord record, Censoring expected) {
        List<LoggedRow> rows = LogSnapshot.cut(List.of(record), T);

        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.censoring()).isEqualTo(expected);
            assertThat(r.snapshotAt()).isEqualTo(T);
            assertThat(r.observed()).isEqualTo(expected instanceof Censoring.Observed);
        });
    }

    @Test
    void recordsDecidedAfterTheSnapshotAreLeftOut() {
        List<LoggedRow> rows = LogSnapshot.cut(List.of(
                answered(1, "psp-a", 0.5, T0, Outcome.SUCCESS),
                answered(2, "psp-a", 0.5, T + 1, Outcome.SUCCESS)), T);

        assertThat(rows).extracting(r -> r.record().attemptId()).containsExactly(1L);
    }

    @Test
    void aRecordWithoutAResponseByTheSnapshotIsRejected() {
        LogRecord late = new LogRecord(9, Logs.ctx(9, "bank-a"), T - 10, Logs.AB, "psp-a", 0.5,
                ResponseKind.TIMEOUT, T + 29_990, LogRecord.NEVER, null);

        assertThatThrownBy(() -> LogSnapshot.cut(List.of(late), T))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no response by the snapshot");
    }

    @Test
    void recordsRejectInconsistentFields() {
        assertThatThrownBy(() -> answered(1, "psp-z", 0.5, T0, Outcome.SUCCESS))
                .hasMessageContaining("not a candidate");
        assertThatThrownBy(() -> answered(1, "psp-a", 0.0, T0, Outcome.SUCCESS))
                .hasMessageContaining("propensity");
        assertThatThrownBy(() -> pending(1, "psp-a", 0.5, T0, LogRecord.NEVER, Outcome.SUCCESS))
                .hasMessageContaining("never learned");
        assertThatThrownBy(() -> pending(1, "psp-a", 0.5, T0, T0 + 5_000, Outcome.PENDING))
                .hasMessageContaining("final");
        assertThatThrownBy(() -> pending(1, "psp-a", 0.5, T0, T0, Outcome.SUCCESS))
                .hasMessageContaining("≥ the response");
    }
}
