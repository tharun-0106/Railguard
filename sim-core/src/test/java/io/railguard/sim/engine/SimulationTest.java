package io.railguard.sim.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.sim.time.VirtualClock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SimulationTest {

    private final Simulation sim = new Simulation(new VirtualClock(1_000));
    private final List<String> fired = new ArrayList<>();

    @Test
    void firesEventsInTimeOrderAndMovesTheClock() {
        sim.schedule(1_300, () -> fired.add("c@" + sim.now()));
        sim.schedule(1_100, () -> fired.add("a@" + sim.now()));
        sim.schedule(1_200, () -> fired.add("b@" + sim.now()));

        sim.runUntil(2_000);

        assertThat(fired).containsExactly("a@1100", "b@1200", "c@1300");
        assertThat(sim.now()).isEqualTo(2_000);
        assertThat(sim.processedEvents()).isEqualTo(3);
    }

    @Test
    void sameTimeEventsFireInSchedulingOrder() {
        sim.schedule(1_100, () -> fired.add("first"));
        sim.schedule(1_100, () -> fired.add("second"));
        sim.schedule(1_100, () -> fired.add("third"));

        sim.runUntil(1_100);

        assertThat(fired).containsExactly("first", "second", "third");
    }

    @Test
    void actionsCanScheduleFollowUpEvents() {
        sim.schedule(1_100, () -> {
            fired.add("start");
            sim.scheduleAfter(50, () -> fired.add("follow-up@" + sim.now()));
            sim.scheduleAfter(0, () -> fired.add("same-time@" + sim.now()));
        });

        sim.runUntil(1_500);

        assertThat(fired).containsExactly("start", "same-time@1100", "follow-up@1150");
    }

    @Test
    void eventsAfterTheEndStayQueued() {
        sim.schedule(1_100, () -> fired.add("in"));
        sim.schedule(5_000, () -> fired.add("out"));

        sim.runUntil(2_000);

        assertThat(fired).containsExactly("in");
        assertThat(sim.pendingEvents()).isEqualTo(1);
        assertThat(sim.now()).isEqualTo(2_000);
    }

    @Test
    void schedulingInThePastIsRejected() {
        sim.runUntil(1_500);

        assertThatThrownBy(() -> sim.schedule(1_499, () -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("past");
        assertThatThrownBy(() -> sim.scheduleAfter(-1, () -> {})).isInstanceOf(IllegalArgumentException.class);
    }
}
