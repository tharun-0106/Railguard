package io.railguard.service.engine;

import static io.railguard.service.engine.Outcomes.Kind.BUSINESS_DECLINE;
import static io.railguard.service.engine.Outcomes.Kind.PENDING;
import static io.railguard.service.engine.Outcomes.Kind.SUCCESS;
import static io.railguard.service.engine.Outcomes.Kind.TECHNICAL_DECLINE;
import static io.railguard.service.engine.Outcomes.Kind.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.ObservedOutcome;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.service.store.Rows;
import io.railguard.service.support.EngineHarness;
import io.railguard.service.support.TestProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class RouterEngineTest {

    static final String UPI_TECHNICAL = "XY"; // payer bank core banking offline
    static final String UPI_BUSINESS = "ZM"; // invalid UPI PIN

    EngineHarness h = new EngineHarness(TestProperties.withResolver(TestProperties.defaults(), "voi", 1.0));

    @Test
    void routesWithAValidPropensityAndPersistsTheDecision() {
        RouterEngine.RouteResult r = h.route(1, "bank-a");

        assertThat(r.attemptKey()).isEqualTo("1-1");
        assertThat(r.decision().policy()).isEqualTo("ts-pa");
        assertThat(r.decision().propensity()).isGreaterThan(0).isLessThanOrEqualTo(1);
        assertThat(r.decision().candidates()).extracting(c -> c.psp())
                .containsExactly("psp-a", "psp-b", "psp-c", "psp-d");
        assertThat(r.decision().chosenIsCandidate()).isTrue();
        assertThat(h.store.decisionsOf(1)).singleElement()
                .satisfies(d -> assertThat(d.decision()).isEqualTo(r.decision()));
        assertThat(h.store.intent(1)).get().extracting(Rows.Intent::state).isEqualTo("ATTEMPTING");
        assertThat(h.store.intent(1)).get().extracting(Rows.Intent::amountBand).isEqualTo(0);
    }

    @Test
    void technicalDeclineCascadesToAnUntriedPspThenStopsAtMaxAttempts() {
        RouterEngine.RouteResult first = h.route(2, "bank-a");
        RouterEngine.ResponseResult r1 = h.respond(first.attemptKey(), TECHNICAL_DECLINE, UPI_TECHNICAL);
        assertThat(r1.next()).isEqualTo("CASCADE");
        assertThat(r1.cascadeTo()).doesNotContain(first.decision().chosenPsp()).hasSize(3);

        RouterEngine.RouteResult second = h.route(2, "bank-a");
        assertThat(second.attemptKey()).isEqualTo("2-2");
        assertThat(second.decision().chosenPsp()).isNotEqualTo(first.decision().chosenPsp());
        assertThat(second.decision().candidates()).extracting(c -> c.psp())
                .doesNotContain(first.decision().chosenPsp());

        RouterEngine.ResponseResult r2 = h.respond(second.attemptKey(), TECHNICAL_DECLINE, "PSP_5XX");
        assertThat(r2.next()).isEqualTo("STOP");
        assertThat(r2.stopReason()).isEqualTo("MAX_ATTEMPTS");
        assertThatThrownBy(() -> h.route(2, "bank-a")).isInstanceOf(ConflictException.class);
    }

    @Test
    void businessDeclineIsNeverRetried() {
        RouterEngine.RouteResult r = h.route(3, "bank-b");
        RouterEngine.ResponseResult res = h.respond(r.attemptKey(), BUSINESS_DECLINE, UPI_BUSINESS);

        assertThat(res.next()).isEqualTo("STOP");
        assertThat(res.intentState()).isEqualTo("FAILED_DEFINITE");
        assertThatThrownBy(() -> h.route(3, "bank-b")).isInstanceOf(ConflictException.class)
                .hasMessageContaining("has ended");
    }

    @Test
    void indeterminateNeverCascadesAndAWebhookResolvesIt() {
        RouterEngine.RouteResult r = h.route(4, "bank-c");
        assertThat(h.respond(r.attemptKey(), TIMEOUT, null).next()).isEqualTo("AWAIT_RESOLUTION");
        assertThatThrownBy(() -> h.route(4, "bank-c")).isInstanceOf(ConflictException.class)
                .hasMessageContaining("INDETERMINATE");

        // a late technical decline still ends the intent: an indeterminate attempt never cascades
        String psp = r.decision().chosenPsp();
        RouterEngine.WebhookResult w = h.webhook(psp, "evt-1", r.attemptKey(), TECHNICAL_DECLINE, UPI_TECHNICAL);
        assertThat(w).isEqualTo(new RouterEngine.WebhookResult(false, true));
        assertThat(h.store.intent(4)).get().extracting(Rows.Intent::state).isEqualTo("FAILED_DEFINITE");
        assertThat(h.store.attemptByKey(r.attemptKey())).get()
                .satisfies(a -> assertThat(a.finalSource()).isEqualTo(ObservedOutcome.Source.WEBHOOK));
        assertThatThrownBy(() -> h.route(4, "bank-c")).isInstanceOf(ConflictException.class);

        assertThat(h.webhook(psp, "evt-1", r.attemptKey(), TECHNICAL_DECLINE, UPI_TECHNICAL).duplicate()).isTrue();
        assertThat(h.webhook(psp, "evt-2", r.attemptKey(), SUCCESS, null))
                .as("a second final outcome is recorded but ignored")
                .isEqualTo(new RouterEngine.WebhookResult(false, false));
    }

    @Test
    void aWebhookBeforeThePendingResponseIsAppliedWhenTheResponseArrives() {
        RouterEngine.RouteResult r = h.route(5, "bank-a");
        assertThat(h.webhook(r.decision().chosenPsp(), "early", r.attemptKey(), SUCCESS, null).applied()).isFalse();

        RouterEngine.ResponseResult res = h.respond(r.attemptKey(), PENDING, null);

        assertThat(res.intentState()).isEqualTo("SUCCEEDED");
        assertThat(h.engine.checkQueue()).isEmpty();
    }

    @Test
    void repeatedResponsesAreIdempotentAndConflictingOnesRefused() {
        RouterEngine.RouteResult r = h.route(6, "bank-a");
        RouterEngine.ResponseResult first = h.respond(r.attemptKey(), PENDING, null);
        RouterEngine.ResponseResult again = h.respond(r.attemptKey(), PENDING, null);

        assertThat(again.intentState()).isEqualTo(first.intentState());
        assertThat(again.next()).isEqualTo("AWAIT_RESOLUTION");
        assertThatThrownBy(() -> h.respond(r.attemptKey(), SUCCESS, null)).isInstanceOf(ConflictException.class);

        RouterEngine.RouteResult s = h.route(7, "bank-a");
        h.respond(s.attemptKey(), SUCCESS, null);
        assertThat(h.respond(s.attemptKey(), SUCCESS, null).intentState()).isEqualTo("SUCCEEDED");
    }

    @Test
    void rejectsWhatItCannotAccept() {
        assertThatThrownBy(() -> h.route(8, "bank-z")).isInstanceOf(InvalidRequestException.class);
        RouterEngine.RouteResult r = h.route(8, "bank-a");
        assertThatThrownBy(() -> h.respond(r.attemptKey(), TECHNICAL_DECLINE, null))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("needs a declineCode");
        assertThatThrownBy(() -> h.respond(r.attemptKey(), TECHNICAL_DECLINE, UPI_BUSINESS))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("BUSINESS");
        assertThatThrownBy(() -> h.respond(r.attemptKey(), TECHNICAL_DECLINE, "CARD_96"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("CARD");
        assertThatThrownBy(() -> h.respond(r.attemptKey(), SUCCESS, "XY")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> h.respond("99-1", SUCCESS, null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> h.webhook("psp-z", "e", r.attemptKey(), SUCCESS, null))
                .isInstanceOf(NotFoundException.class);
        String other = r.decision().chosenPsp().equals("psp-a") ? "psp-b" : "psp-a";
        assertThatThrownBy(() -> h.webhook(other, "e", r.attemptKey(), SUCCESS, null))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> h.webhook(r.decision().chosenPsp(), "e", r.attemptKey(), PENDING, null))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> h.engine.route(new RouterEngine.RouteCommand(8, PaymentMethod.CARD, 30_000,
                "bank-a"))).isInstanceOf(ConflictException.class).hasMessageContaining("different");
    }

    @Test
    void theAllocatorChecksThroughTheGateAndTheAnswerResolvesTheAttempt() {
        RouterEngine.RouteResult r = h.route(9, "bank-d");
        h.respond(r.attemptKey(), PENDING, null);
        h.psp.answer(r.attemptKey(), new StatusCheckResult.Resolved(Outcome.SUCCESS));

        assertThat(h.engine.checkQueue()).singleElement().satisfies(e -> {
            assertThat(e.gate()).isEqualTo("DEFERRED");
            assertThat(e.deferredBy()).containsExactly("MIN_DELAY");
            assertThat(e.score()).isNull();
        });
        h.advance(89_000);
        assertThat(h.store.allChecks()).as("nothing before 90 s").isEmpty();

        h.advance(1_000);
        assertThat(h.store.allChecks()).singleElement().satisfies(c -> {
            assertThat(c.sentAt()).isEqualTo(EngineHarness.T0 + 90_000);
            assertThat(c.result()).isNull();
        });
        assertThat(h.answers.size()).isEqualTo(1);
        h.answers.runAll();

        assertThat(h.psp.calls()).singleElement().satisfies(c -> assertThat(c.attemptKey()).isEqualTo("9-1"));
        assertThat(h.store.allChecks()).singleElement().satisfies(c -> assertThat(c.result()).isEqualTo("SUCCESS"));
        assertThat(h.store.attemptByKey("9-1")).get()
                .satisfies(a -> assertThat(a.finalSource()).isEqualTo(ObservedOutcome.Source.STATUS_CHECK));
        assertThat(h.store.intent(9)).get().extracting(Rows.Intent::state).isEqualTo("SUCCEEDED");
        assertThat(h.engine.checkQueue()).isEmpty();
        assertThat(h.registry.get("railguard.status.checks").tag("bank", "bank-d").counter().count()).isEqualTo(1);
        assertThat(h.registry.get("railguard.attempt.finals").tag("outcome", "success").counter().count())
                .isEqualTo(1);
    }

    @Test
    void neverChecksAnAttemptMoreThanTheCapAllows() {
        for (long id = 1_000; id < 1_010; id++) {
            h.respond(h.route(id, "bank-b").attemptKey(), SUCCESS, null); // earns 10 checks of credit
        }
        RouterEngine.RouteResult r = h.route(10, "bank-a");
        h.respond(r.attemptKey(), PENDING, null);
        for (int s = 0; s < 120; s++) {
            h.advance(1_000);
            h.answers.runAll();
        }
        assertThat(h.store.allChecks()).hasSize(3);
        RouterEngine.QueueEntry e = h.engine.checkQueue().getFirst();
        assertThat(e.gate()).isEqualTo("DEFERRED");
        assertThat(e.deferredBy()).contains("PER_ATTEMPT_CAP");
        assertThat(e.checksSent()).isEqualTo(3);
    }

    @Test
    void scheduleResolverChecksOnItsSchedule() {
        EngineHarness s = new EngineHarness(TestProperties.withResolver(TestProperties.defaults(), "schedule", 0));
        RouterEngine.RouteResult r = s.route(11, "bank-a");
        s.respond(r.attemptKey(), PENDING, null);
        s.advance(90_000);
        assertThat(s.store.allChecks()).extracting(Rows.StatusCheck::sentAt)
                .containsExactly(EngineHarness.T0 + 90_000);
        assertThat(s.engine.checkQueue().getFirst().score()).as("no allocator, no score").isNull();
    }

    @Test
    void healthReportsEveryPspAndBank() {
        List<RouterEngine.PspHealth> health = h.engine.health();
        assertThat(health).extracting(RouterEngine.PspHealth::psp).containsExactly("psp-a", "psp-b", "psp-c", "psp-d");
        assertThat(health).allSatisfy(p -> assertThat(p.banks()).hasSize(8));
    }

    @Test
    void restartRebuildsTheSameState() {
        // traffic that moves the posterior, the detector, the gate, the allocator and the cascades
        long id = 100;
        for (int i = 0; i < 300; i++) { // a healthy history, so the detector's reference rate is low
            h.respond(h.route(id++, "bank-h").attemptKey(), SUCCESS, null);
            h.advance(100);
        }
        long firstFailing = id;
        for (int i = 0; i < 60; i++) {
            RouterEngine.RouteResult r = h.route(id++, "bank-h");
            h.respond(r.attemptKey(), TECHNICAL_DECLINE, UPI_TECHNICAL);
            RouterEngine.RouteResult again = h.route(r.intentId(), "bank-h");
            h.respond(again.attemptKey(), TECHNICAL_DECLINE, UPI_TECHNICAL);
            h.advance(200);
        }
        for (int i = 0; i < 20; i++) {
            h.respond(h.route(id++, "bank-b").attemptKey(), SUCCESS, null);
        }
        for (int i = 0; i < 6; i++) {
            h.respond(h.route(id++, "bank-a").attemptKey(), i % 2 == 0 ? PENDING : TIMEOUT, null);
        }
        h.advance(92_000);
        h.answers.runAll();
        RouterEngine.RouteResult cascading = h.route(id++, "bank-c");
        h.respond(cascading.attemptKey(), TECHNICAL_DECLINE, UPI_TECHNICAL);
        RouterEngine.RouteResult inFlight = h.route(id++, "bank-c");
        h.webhook(inFlight.decision().chosenPsp(), "early", inFlight.attemptKey(), SUCCESS, null);
        // snapshot at a 5-s boundary, where both runs recompute the pending pseudo-counts
        h.clock.set(Math.floorDiv(h.clock.nowMillis(), 5_000) * 5_000 + 5_000);
        RouterEngine.Snapshot before = h.engine.snapshot();
        assertThat(before.health().values()).as("an outage was detected").containsAnyOf("DEGRADED", "DOWN");
        assertThat(before.openAttempts()).hasSize(7);

        RouterEngine.Snapshot after = h.restart().snapshot();

        assertThat(after).usingRecursiveComparison().isEqualTo(before);
        assertThatThrownBy(() -> h.route(firstFailing, "bank-h")).isInstanceOf(ConflictException.class);
        assertThat(h.route(cascading.intentId(), "bank-c").attemptNumber()).isEqualTo(2);
        assertThat(h.respond(inFlight.attemptKey(), PENDING, null).intentState())
                .as("the early webhook survives a restart").isEqualTo("SUCCEEDED");
    }
}
