package io.railguard.sim.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;

class EventQueuePropertyTest {

    @Property
    void pollsInTimeThenSchedulingOrder(
            @ForAll @Size(max = 200) List<@LongRange(min = 0, max = 50) Long> times) {
        var queue = new EventQueue();
        for (long t : times) {
            queue.add(t, () -> {});
        }

        List<EventQueue.Event> polled = new ArrayList<>();
        while (!queue.isEmpty()) {
            polled.add(queue.poll());
        }

        assertThat(polled).hasSize(times.size());
        for (int i = 1; i < polled.size(); i++) {
            EventQueue.Event prev = polled.get(i - 1);
            EventQueue.Event next = polled.get(i);
            assertThat(next.timeMillis()).isGreaterThanOrEqualTo(prev.timeMillis());
            if (next.timeMillis() == prev.timeMillis()) {
                assertThat(next.seq()).isGreaterThan(prev.seq());
            }
        }
    }

    @Property
    void sameInsertionsGiveSameOrder(@ForAll @Size(max = 100) List<@LongRange(min = 0, max = 20) Long> times) {
        assertThat(order(times)).isEqualTo(order(times));
    }

    private static List<Long> order(List<Long> times) {
        var queue = new EventQueue();
        times.forEach(t -> queue.add(t, () -> {}));
        List<Long> seqs = new ArrayList<>();
        while (!queue.isEmpty()) {
            seqs.add(queue.poll().seq());
        }
        return seqs;
    }
}
