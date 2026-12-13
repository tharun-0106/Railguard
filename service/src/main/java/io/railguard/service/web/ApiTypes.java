package io.railguard.service.web;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.Decision;
import io.railguard.service.engine.Outcomes;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/** Request and response bodies of the v1 API (DESIGN §12). */
final class ApiTypes {

    private ApiTypes() {}

    /** {@code POST /v1/route}: a new intent, or the same intent again to cascade after a technical decline. */
    record RouteRequest(@NotNull @Positive Long intentId, @NotNull PaymentMethod method,
            @NotNull @Positive Long amountPaise, @NotBlank @Size(max = 64) String bank) {}

    record CandidateView(String psp, double score) {}

    record RouteResponse(long intentId, int attemptNumber, String attemptKey, String psp, String policy,
            double propensity, List<CandidateView> candidates, String reason) {

        static RouteResponse of(long intentId, int attemptNumber, String attemptKey, Decision d) {
            return new RouteResponse(intentId, attemptNumber, attemptKey, d.chosenPsp(), d.policy(), d.propensity(),
                    d.candidates().stream().map(c -> new CandidateView(c.psp(), c.score())).toList(), d.reason());
        }
    }

    /** {@code POST /v1/outcomes}: the PSP's synchronous answer to an attempt. */
    record OutcomeRequest(@NotBlank @Size(max = 64) String attemptKey, @NotNull Outcomes.Kind outcome,
            @Size(max = 32) String declineCode, @NotNull @PositiveOrZero Long latencyMs) {}

    /** {@code POST /v1/webhooks/{psp}}: an attempt's final outcome, pushed by the PSP. */
    record WebhookRequest(@NotBlank @Size(max = 128) String eventId, @NotBlank @Size(max = 64) String attemptKey,
            @NotNull Outcomes.Kind outcome, @Size(max = 32) String declineCode) {}

    record OutcomeView(String kind, String declineCode, Instant at) {}

    record DecisionView(String policy, double propensity, List<CandidateView> candidates, String reason,
            Instant decidedAt) {}

    record CheckView(Instant sentAt, boolean customerInitiated, String result, String resultCode, Instant answeredAt) {}

    record AttemptView(int attemptNumber, String attemptKey, String psp, Instant createdAt, DecisionView decision,
            OutcomeView response, Long latencyMs, OutcomeView finalOutcome, String finalSource,
            List<CheckView> statusChecks) {}

    /** {@code GET /v1/payments/{intentId}}. */
    record PaymentView(long intentId, String state, PaymentMethod method, long amountPaise, int amountBand, String bank,
            Instant createdAt, List<AttemptView> attempts) {}

    /** One entry of {@code GET /v1/checks/queue}. */
    record QueueView(String attemptKey, long intentId, String psp, String bank, String kind, Instant createdAt,
            Instant respondedAt, int checksSent, int checksInWindow, String gate, List<String> deferredBy,
            Instant notBefore, Double score) {}
}
