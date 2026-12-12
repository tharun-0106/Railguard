package io.railguard.ope.log;

import static io.railguard.ope.Logs.T0;
import static io.railguard.ope.Logs.TECH;
import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.outcome.Outcome;
import io.railguard.ope.Logs;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;

/** A later snapshot never shows fewer rows or more pending rows, and never changes an observed reward. */
class LogSnapshotPropertyTest {

    static List<LogRecord> randomLog(long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        List<LogRecord> log = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            long decided = T0 + rng.nextLong(3_600_000);
            String psp = rng.nextBoolean() ? "psp-a" : "psp-b";
            if (rng.nextInt(3) == 0) {
                boolean learned = rng.nextInt(5) > 0;
                Outcome o = rng.nextBoolean() ? Outcome.SUCCESS : TECH;
                log.add(Logs.pending(i, psp, 0.5, decided,
                        learned ? decided + 1_000 + rng.nextLong(7_200_000) : LogRecord.NEVER, learned ? o : null));
            } else {
                log.add(Logs.answered(i, psp, 0.5, decided, rng.nextBoolean() ? Outcome.SUCCESS : TECH));
            }
        }
        return log;
    }

    @Property(tries = 300)
    void laterSnapshotsOnlyResolveRows(@ForAll long seed, @ForAll @LongRange(min = 0, max = 10_000_000) long gap) {
        List<LogRecord> log = randomLog(seed);
        long t1 = T0 + 3_600_000 + 1_000;
        List<LoggedRow> early = LogSnapshot.cut(log, t1);
        List<LoggedRow> late = LogSnapshot.cut(log, t1 + gap);

        assertThat(late).hasSameSizeAs(early);
        assertThat(late.stream().filter(r -> !r.observed()).count())
                .isLessThanOrEqualTo(early.stream().filter(r -> !r.observed()).count());
        for (int i = 0; i < early.size(); i++) {
            assertThat(late.get(i).record()).isSameAs(early.get(i).record());
            if (early.get(i).observed()) {
                assertThat(late.get(i).censoring()).isEqualTo(early.get(i).censoring());
            }
        }
    }
}
