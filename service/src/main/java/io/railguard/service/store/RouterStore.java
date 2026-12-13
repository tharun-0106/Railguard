package io.railguard.service.store;

import io.railguard.core.routing.ObservedOutcome;
import io.railguard.service.store.Rows.Attempt;
import io.railguard.service.store.Rows.DecisionRow;
import io.railguard.service.store.Rows.Intent;
import io.railguard.service.store.Rows.RebuildData;
import io.railguard.service.store.Rows.StatusCheck;
import io.railguard.service.store.Rows.StoredOutcome;
import io.railguard.service.store.Rows.Webhook;
import java.util.List;
import java.util.Optional;

/**
 * Persistence of the live router (DESIGN §12): the source of truth its in-memory state is rebuilt
 * from. Only the router engine writes, one call at a time.
 */
public interface RouterStore {

    /** Inserts a new intent; false (and nothing written) if the id exists. */
    boolean insertIntent(Intent intent);

    Optional<Intent> intent(long intentId);

    void updateIntentState(long intentId, String state, long atMillis);

    /** Inserts a routed attempt and its decision together. */
    void insertAttempt(Attempt attempt, DecisionRow decision);

    Optional<Attempt> attemptByKey(String attemptKey);

    void recordResponse(long attemptId, StoredOutcome response, long atMillis, long latencyMs, long seq);

    void recordFinal(long attemptId, StoredOutcome outcome, ObservedOutcome.Source source, long atMillis, long seq);

    void insertStatusCheck(StatusCheck check);

    void recordStatusCheckResult(long checkId, String result, String resultCode, long answeredAtMillis);

    /** Inserts a webhook; false (and nothing written) if its (PSP, event id) was seen before. */
    boolean insertWebhook(Webhook webhook);

    /** Webhooks for the attempt that have not been applied, oldest first. */
    List<Webhook> unappliedWebhooks(long attemptId);

    void markWebhookApplied(String psp, String eventId);

    /**
     * Everything a restart replays: every open intent with all its attempts; every attempt that responded
     * or resolved at or after {@code sinceMillis}; status checks sent since then or for attempts still
     * open; the first attempts and allocator (non-customer) checks since then; and the largest sequence
     * number, attempt id and time stored.
     */
    RebuildData loadRebuild(long sinceMillis);

    // --- views ---

    List<Attempt> attemptsOf(long intentId);

    List<DecisionRow> decisionsOf(long intentId);

    List<StatusCheck> statusChecksOf(long intentId);
}
