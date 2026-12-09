package io.railguard.core.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.routing.Decision.Candidate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DecisionTest {

    @Test
    void copiesCandidatesDefensively() {
        List<Candidate> candidates = new ArrayList<>(List.of(new Candidate("psp-a", 0.9)));
        Decision d = new Decision("static", candidates, "psp-a", 1.0, "fixed");
        candidates.add(new Candidate("psp-b", 0.1));

        assertThat(d.candidates()).containsExactly(new Candidate("psp-a", 0.9));
    }

    @Test
    void knowsWhetherChosenIsACandidate() {
        List<Candidate> c = List.of(new Candidate("psp-a", 0.9), new Candidate("psp-b", 0.5));

        assertThat(new Decision("p", c, "psp-b", 0.5, "").chosenIsCandidate()).isTrue();
        assertThat(new Decision("p", c, "psp-z", 0.5, "").chosenIsCandidate()).isFalse();
    }

    @Test
    void acceptsSemanticallyBadValuesSoTheAuditorCanReportThem() {
        Decision d = new Decision("", List.of(), "psp-a", 0.0, "");

        assertThat(d.propensity()).isZero();
    }

    @Test
    void rejectsNulls() {
        assertThatThrownBy(() -> new Decision(null, List.of(), "a", 1, "")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Decision("p", null, "a", 1, "")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Decision("p", List.of(), null, 1, "")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Candidate(null, 1)).isInstanceOf(NullPointerException.class);
    }
}
